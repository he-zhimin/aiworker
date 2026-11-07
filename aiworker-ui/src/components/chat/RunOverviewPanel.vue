<script setup lang="ts">
import { ref, computed, watch, onMounted, onBeforeUnmount } from 'vue'
import { Connection, Loading, Expand, Fold, Aim, Files, Tools, UserFilled, Document } from '@element-plus/icons-vue'
import { useToolLabel } from '@/composables/useToolLabel'
import { hasRunOverviewContent } from '@/composables/chatSession'
import type { Message, MessageSegment, DelegationNode, PlanMeta, GeneratedFile } from '@/types'
import PlanStepsPanel from './PlanStepsPanel.vue'
import DelegationNodeView from './DelegationNodeView.vue'

/**
 * Always-on "run overview" rail mounted beside the chat thread. It surfaces the
 * data the agent already streams — the execution plan and the live sub-agent
 * delegation tree — so long-running tasks can be tracked without scrolling back
 * through the message history.
 *
 * Purely derived from the reactive chat messages: the plan lives on the latest
 * assistant message's metadata, and each delegation timeline segment becomes a
 * top-level node in the sub-agent tree. No extra API calls — the sub-agent
 * REST surface is admin-gated, but the same state arrives over the chat stream.
 *
 * Visibility: shown whenever there is something to show, and additionally kept
 * mounted with a "planning…" placeholder while a plan-capable agent is running
 * so the rail does not pop in and out at the start of every turn. For non-plan
 * agents it stays hidden until an actual plan or delegation appears. On narrow
 * viewports the expanded rail floats over the chat as a drawer instead of
 * squeezing the conversation column.
 */
const props = defineProps<{
  messages: Message[]
  isGenerating: boolean
  /** Active agent type; "plan_execute" agents get the planning placeholder. */
  agentType?: string
  /** Rendered inside MainLayout's dedicated rail column. The rail already owns
   *  responsive behaviour (hidden on mobile, width-resizable), so the panel
   *  must not also switch to a fixed drawer overlay on narrow viewports. */
  embedded?: boolean
}>()

const emit = defineEmits<{
  (e: 'update:collapsed', value: boolean): void
}>()

const { getToolLabel } = useToolLabel()

const collapsed = ref(false)

// Narrow-viewport handling: below this width the standalone expanded rail
// overlays the chat as a drawer (rather than display:none, which hid the
// feature entirely). Inside MainLayout's rail (`embedded`) the column itself is
// the responsive surface, so the drawer fallback is suppressed.
const narrowViewport = ref(false)
let mql: MediaQueryList | null = null
function onMqlChange(e: MediaQueryListEvent | MediaQueryList) {
  narrowViewport.value = e.matches
  // Default to collapsed on narrow screens so the drawer never covers the chat
  // unprompted; the user expands it deliberately.
  if (e.matches && !props.embedded) collapsed.value = true
}
onMounted(() => {
  mql = window.matchMedia('(max-width: 1280px)')
  onMqlChange(mql)
  mql.addEventListener('change', onMqlChange)
})
onBeforeUnmount(() => {
  mql?.removeEventListener('change', onMqlChange)
})

const isNarrow = computed(() => narrowViewport.value && !props.embedded)

// 宿主轨道（embedded）需要跟着折叠态收缩自身宽度，故向外同步该状态。
watch(collapsed, (value) => emit('update:collapsed', value))

/** The most recent assistant message — the turn whose progress we track. */
const latestAssistant = computed<Message | undefined>(() => {
  for (let i = props.messages.length - 1; i >= 0; i--) {
    if (props.messages[i].role === 'assistant') return props.messages[i]
  }
  return undefined
})

const currentPlan = computed<PlanMeta | undefined>(() => latestAssistant.value?.metadata?.plan)

/** Delegation segments carry a "→" tool-name prefix injected upstream. */
function isDelegationSegment(seg: MessageSegment): boolean {
  return seg.type === 'tool_call' && (seg.toolName || '').startsWith('→')
}

function toNode(seg: MessageSegment): DelegationNode {
  const raw = (seg.toolName || '').replace(/^→\s*/, '').trim()
  const status: DelegationNode['status'] =
    seg.status === 'error' ? 'error' : seg.status === 'completed' ? 'completed' : 'running'
  return {
    subagentId: seg.subagentId || seg.id,
    agentName: getToolLabel(raw) || raw,
    status,
    depth: 1,
    task: seg.toolArgs,
    plan: seg.childTimeline?.plan,
    tools: seg.childTimeline?.tools,
    result: seg.toolResult,
    stale: seg.delegationStale,
    async: seg.delegationAsync,
    children: seg.childTimeline?.children || [],
  }
}

const subagentNodes = computed<DelegationNode[]>(() =>
  (latestAssistant.value?.metadata?.segments || []).filter(isDelegationSegment).map(toNode)
)

const runningSubagents = computed(() => subagentNodes.value.filter(n => n.status === 'running').length)

const generatedFiles = computed<GeneratedFile[]>(() => latestAssistant.value?.metadata?.generatedFiles || [])

const planProgress = computed(() => {
  const p = currentPlan.value
  if (!p?.steps?.length) return ''
  const done = p.stepResults?.filter(r => r?.status === 'completed').length || 0
  return `${done}/${p.steps.length}`
})

const hasContent = computed(() => hasRunOverviewContent(props.messages))

/* ===== 工具调用时间线 ===== */
type ToolTimelineStatus = 'running' | 'completed' | 'error' | 'awaiting_approval'

interface ToolTimelineEntry {
  id: string
  name: string
  status: ToolTimelineStatus
  time?: number
}

const toolTimeline = computed<ToolTimelineEntry[]>(() => {
  const segs = latestAssistant.value?.metadata?.segments || []
  return segs
    .filter((s) => s.type === 'tool_call' && !isDelegationSegment(s))
    .map((s) => {
      let status: ToolTimelineStatus = 'running'
      if (s.status === 'error') status = 'error'
      else if (s.status === 'completed') status = 'completed'
      else if (s.toolSuccess === false) status = 'error'
      return {
        id: s.id,
        name: getToolLabel(s.toolName || '') || s.toolName || 'tool',
        status,
        time: s.timestamp,
      }
    })
})

/* ===== 人工介入 ===== */
interface HumanHandoff {
  reason: string
  tool: string
  status: string
}

const humanHandoff = computed<HumanHandoff | null>(() => {
  const meta = latestAssistant.value?.metadata
  const approval = meta?.pendingApproval
  if (!approval) return null
  return {
    reason: approval.reason || approval.summary || '',
    tool: approval.toolName,
    status: approval.status,
  }
})

/** 'idle' → nobody involved yet; 'taken-over' → a human runs the session;
 *  'handed-back' → the human answered and handed control back to the agent. */
const handoffState = ref<'idle' | 'taken-over' | 'handed-back'>('idle')

function takeOverSession() {
  handoffState.value = 'taken-over'
  window.dispatchEvent(new CustomEvent('mc:human-takeover'))
}

function handBackToAgent() {
  handoffState.value = 'handed-back'
  window.dispatchEvent(new CustomEvent('mc:human-handover'))
}

/* ===== 审计日志预览 ===== */
const auditEntries = computed(() => {
  const calls = latestAssistant.value?.metadata?.toolCalls || []
  return calls.slice(-5).reverse().map((c) => ({
    name: getToolLabel(c.name || '') || c.name,
    ok: c.status === 'completed' && c.success !== false,
    awaiting: c.status === 'awaiting_approval',
  }))
})

/** Plan-capable agents earn the placeholder so the rail stays stable mid-run. */
const expectsPlan = computed(() => props.agentType === 'plan_execute')

/** Keep the rail mounted while a plan-capable agent runs, even before the plan
 *  has streamed in — avoids the rail flickering in once per turn. */
const showPanel = computed(() => hasContent.value || (props.isGenerating && expectsPlan.value))

/** Show the "planning…" placeholder only when a plan is genuinely expected. */
const planning = computed(() => !currentPlan.value && props.isGenerating && expectsPlan.value)

/** The floating-drawer backdrop is only relevant on narrow, expanded state. */
const showBackdrop = computed(() => isNarrow.value && !collapsed.value && showPanel.value)

/** Derive a CSS class from the filename extension for a lightweight file-type icon. */
function fileIconClass(filename: string): string {
  const ext = (filename.split('.').pop() || '').toLowerCase()
  return `is-${ext}`
}

/** 格式化时间戳为 HH:mm:ss 或相对时间 */
function formatTime(ts?: number): string {
  if (ts == null) return ''
  const date = new Date(ts)
  return date.toLocaleTimeString('zh-CN', { hour12: false })
}
</script>

<template>
  <teleport to="body" :disabled="!showBackdrop">
    <div v-if="showBackdrop" class="run-overview__backdrop" @click="collapsed = true"></div>
  </teleport>

  <aside
    v-if="showPanel"
    class="run-overview"
    :class="{ 'is-collapsed': collapsed, 'is-narrow': isNarrow, 'is-embedded': embedded }"
  >
    <!-- Collapsed rail: badges only -->
    <button
      v-if="collapsed"
      class="run-overview__rail"
      :title="$t('chat.runOverview.expand')"
      @click="collapsed = false"
    >
      <el-icon :size="16"><Expand /></el-icon>
      <span v-if="planProgress" class="run-overview__rail-badge">{{ planProgress }}</span>
      <span v-if="subagentNodes.length" class="run-overview__rail-badge is-sub">
        <el-icon :size="12"><Connection /></el-icon>{{ subagentNodes.length }}
      </span>
      <span v-if="generatedFiles.length" class="run-overview__rail-badge is-file">
        {{ generatedFiles.length }}
      </span>
      <el-icon v-if="isGenerating" class="run-overview__rail-live is-loading" :size="13"><Loading /></el-icon>
    </button>

    <template v-else>
      <header class="run-overview__header">
        <span class="run-overview__title">{{ $t('chat.runOverview.taskMonitor') }}</span>
        <span v-if="latestAssistant && latestAssistant.id" class="run-overview__task-id">Task #{{ String(latestAssistant.id).slice(-4) }}</span>
        <span v-if="latestAssistant && latestAssistant.status" class="run-overview__status" :class="latestAssistant.status"></span>
        <el-icon
          v-if="isGenerating"
          class="run-overview__live is-loading"
          :title="$t('chat.runOverview.running')"
          :size="13"
        ><Loading /></el-icon>
        <button
          class="run-overview__collapse"
          :title="$t('chat.runOverview.collapse')"
          @click="collapsed = true"
        ><el-icon :size="15"><Fold /></el-icon></button>
      </header>

      <div class="run-overview__body">
        <!-- Plan card -->
        <section class="run-overview__card">
          <div class="run-overview__card-head">
            <span class="run-overview__card-icon is-plan"><el-icon :size="12"><Aim /></el-icon></span>
            <span class="run-overview__card-title">{{ $t('chat.runOverview.plan') }}</span>
            <span v-if="planProgress" class="run-overview__card-badge">{{ planProgress }}</span>
          </div>
          <PlanStepsPanel
            v-if="currentPlan"
            :plan="currentPlan"
            :is-generating="isGenerating"
          />
          <p v-else-if="planning" class="run-overview__empty is-planning">
            <el-icon class="is-loading" :size="13"><Loading /></el-icon>
            {{ $t('chat.runOverview.planning') }}
          </p>
          <p v-else class="run-overview__empty">{{ $t('chat.runOverview.noPlan') }}</p>
        </section>

        <!-- Sub-agents card -->
        <section class="run-overview__card">
          <div class="run-overview__card-head">
            <span class="run-overview__card-icon is-sub"><el-icon :size="12"><Connection /></el-icon></span>
            <span class="run-overview__card-title">{{ $t('chat.runOverview.subagents') }}</span>
            <span v-if="runningSubagents" class="run-overview__card-badge is-live">
              {{ runningSubagents }} {{ $t('chat.runOverview.running') }}
            </span>
          </div>
          <div v-if="subagentNodes.length" class="run-overview__subagents">
            <DelegationNodeView
              v-for="node in subagentNodes"
              :key="node.subagentId"
              :node="node"
            />
          </div>
          <p v-else class="run-overview__empty">{{ $t('chat.runOverview.noSubagents') }}</p>
        </section>

        <!-- Generated files card -->
        <section v-if="generatedFiles.length" class="run-overview__card">
          <div class="run-overview__card-head">
            <span class="run-overview__card-icon is-file"><el-icon :size="12"><Files /></el-icon></span>
            <span class="run-overview__card-title">{{ $t('chat.runOverview.files') }}</span>
            <span class="run-overview__card-badge">{{ generatedFiles.length }}</span>
          </div>
          <div class="run-overview__files">
            <a
              v-for="(file, idx) in generatedFiles"
              :key="idx"
              :href="file.url"
              target="_blank"
              rel="noopener"
              class="run-overview__file"
              :title="file.filename"
            >
              <span class="run-overview__file-icon" :class="fileIconClass(file.filename)"></span>
              <span class="run-overview__file-name">{{ file.filename }}</span>
            </a>
          </div>
        </section>

        <!-- Tool call timeline -->
        <section v-if="toolTimeline.length" class="run-overview__card">
          <div class="run-overview__card-head">
            <span class="run-overview__card-icon is-tool"><el-icon :size="12"><Tools /></el-icon></span>
            <span class="run-overview__card-title">{{ $t('chat.runOverview.tools') }}</span>
            <span class="run-overview__card-badge">{{ toolTimeline.length }}</span>
          </div>
          <ol class="run-overview__timeline">
            <li
              v-for="entry in toolTimeline"
              :key="entry.id"
              class="run-overview__timeline-item"
              :class="entry.status"
            >
              <span class="run-overview__timeline-dot"></span>
              <span class="run-overview__timeline-name">{{ entry.name }}</span>
              <span class="run-overview__timeline-time">{{ formatTime(entry.time) }}</span>
            </li>
          </ol>
        </section>

        <!-- Human handoff card -->
        <section class="run-overview__card is-human" :class="{ 'is-active': humanHandoff }">
          <div class="run-overview__card-head">
            <span class="run-overview__card-icon is-human"><el-icon :size="12"><UserFilled /></el-icon></span>
            <span class="run-overview__card-title">{{ $t('chat.runOverview.human') }}</span>
            <span v-if="humanHandoff" class="run-overview__card-badge is-waiting">
              {{ $t('chat.runOverview.waitingHuman') }}
            </span>
          </div>
          <template v-if="humanHandoff">
            <div class="run-overview__human-reason">
              <span class="run-overview__human-label">{{ $t('chat.runOverview.reason') }}</span>
              <span class="run-overview__human-text">{{ humanHandoff.reason || humanHandoff.tool }}</span>
            </div>
            <div class="run-overview__human-actions">
              <button
                class="run-overview__human-btn is-primary"
                :disabled="handoffState === 'taken-over'"
                @click="takeOverSession"
              >{{ $t('chat.runOverview.takeover') }}</button>
              <button
                class="run-overview__human-btn"
                :disabled="handoffState === 'handed-back'"
                @click="handBackToAgent"
              >{{ $t('chat.runOverview.handover') }}</button>
            </div>
          </template>
          <p v-else class="run-overview__empty">{{ $t('chat.runOverview.noHuman') }}</p>
        </section>

        <!-- Audit log preview -->
        <section v-if="auditEntries.length" class="run-overview__card">
          <div class="run-overview__card-head">
            <span class="run-overview__card-icon is-audit"><el-icon :size="12"><Document /></el-icon></span>
            <span class="run-overview__card-title">{{ $t('chat.runOverview.audit') }}</span>
            <span class="run-overview__card-badge">{{ auditEntries.length }}</span>
          </div>
          <ul class="run-overview__audit">
            <li
              v-for="(entry, idx) in auditEntries"
              :key="idx"
              class="run-overview__audit-item"
              :class="{ 'is-ok': entry.ok, 'is-awaiting': entry.awaiting }"
            >
              <span class="run-overview__audit-dot"></span>
              <span class="run-overview__audit-name">{{ entry.name }}</span>
            </li>
          </ul>
        </section>
      </div>
    </template>
  </aside>
</template>

<style scoped>
.run-overview {
  width: 340px;
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  border-left: 1px solid var(--mc-border-light);
  background: var(--mc-bg-muted, #f5f6f8);
  overflow: hidden;
  min-height: 0;
  transition: width 0.2s ease;
}
.run-overview.is-collapsed {
  width: 44px;
}

/* Hosted inside MainLayout's rail: the rail owns the column width (user-draggable),
   so the panel fills it instead of using its own fixed 340px. When collapsed the
   rail shrinks to 44px, so the panel stays at 100% either way. */
.run-overview.is-embedded {
  width: 100%;
  border-left: 0;
}

/* Narrow viewports: the expanded rail floats over the chat as a drawer instead
   of squeezing the conversation column. The collapsed rail (44px) stays in flow. */
.run-overview.is-narrow:not(.is-collapsed) {
  position: fixed;
  top: 0;
  right: 0;
  bottom: 0;
  width: min(340px, 88vw);
  z-index: 2000;
  box-shadow: -4px 0 24px rgba(0, 0, 0, 0.18);
}
.run-overview__backdrop {
  position: fixed;
  inset: 0;
  z-index: 1999;
  background: rgba(0, 0, 0, 0.3);
}

.run-overview__rail {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 10px 0;
  width: 100%;
  border: none;
  background: transparent;
  cursor: pointer;
  color: var(--mc-text-tertiary);
}
.run-overview__rail:hover {
  color: var(--mc-primary);
}
.run-overview__rail-badge {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  font-size: 11px;
  font-weight: 600;
  color: var(--mc-text-secondary);
  background: var(--mc-bg-sunken, #f3f0ed);
  border: 1px solid var(--mc-border-light);
  border-radius: 10px;
  padding: 1px 6px;
}
.run-overview__rail-badge.is-sub {
  color: var(--mc-primary);
}
.run-overview__rail-badge.is-file {
  color: var(--mc-success, #67c23a);
}
.run-overview__rail-live {
  color: var(--mc-primary);
}

.run-overview__header {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 14px 16px 8px;
  flex-shrink: 0;
}
.run-overview__title {
  font-weight: 700;
  font-size: 15px;
  letter-spacing: 0.01em;
  color: var(--mc-text-primary);
}
.run-overview__task-id {
  font-size: 12px;
  font-weight: 600;
  color: var(--mc-text-secondary);
  margin-left: 8px;
}
.run-overview__status {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 11px;
  font-weight: 600;
  padding: 1px 6px;
  border-radius: 10px;
  margin-left: 8px;
}
.run-overview__status.running {
  background: rgba(51, 112, 255, 0.1);
  color: var(--mc-primary);
  border: 1px solid rgba(51, 112, 255, 0.3);
}
.run-overview__status.awaiting_approval {
  background: rgba(255, 165, 0, 0.1);
  color: var(--mc-warning, #ff9900);
  border: 1px solid rgba(255, 165, 0, 0.3);
}
.run-overview__status.interrupted {
  background: rgba(255, 100, 100, 0.1);
  color: var(--mc-danger, #ff4d4f);
  border: 1px solid rgba(255, 100, 100, 0.3);
}
.run-overview__status.failed {
  background: rgba(239, 68, 55, 0.1);
  color: var(--mc-danger, #dc2626);
  border: 1px solid rgba(239, 68, 55, 0.3);
}
.run-overview__status.completed {
  background: rgba(82, 196, 26, 0.1);
  color: var(--mc-success, #52c41a);
  border: 1px solid rgba(82, 196, 26, 0.3);
}
.run-overview__live {
  color: var(--mc-primary);
}
.run-overview__collapse {
  margin-left: auto;
  border: none;
  background: transparent;
  cursor: pointer;
  color: var(--mc-text-tertiary);
  display: flex;
  align-items: center;
  padding: 2px;
  border-radius: 4px;
}
.run-overview__collapse:hover {
  color: var(--mc-text-primary);
  background: var(--mc-bg-hover, #f0ece8);
}

.run-overview__body {
  flex: 1;
  overflow-y: auto;
  padding: 4px 14px 16px;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

/* Card wrapper for each section — white surface on the muted rail */
.run-overview__card {
  background: var(--mc-bg-elevated, #ffffff);
  border: 1px solid var(--mc-border-light);
  border-radius: 12px;
  padding: 12px 14px;
  box-shadow: 0 1px 2px rgba(31, 35, 41, 0.04);
  margin-bottom: 12px;
}
.run-overview__card-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
}
.run-overview__card-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  flex-shrink: 0;
  border-radius: 50%;
  border: 1.5px solid var(--mc-border, #d5d9e0);
  color: var(--mc-text-secondary);
}
.run-overview__card-icon.is-tool {
  color: var(--mc-primary);
  border-color: rgba(51, 112, 255, 0.4);
}
.run-overview__card-icon.is-human {
  color: var(--mc-danger);
  border-color: rgba(255, 68, 85, 0.4);
}
.run-overview__card-icon.is-audit {
  color: var(--mc-primary);
  border-color: rgba(0, 0, 0, 0.3);
}
.run-overview__card-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--mc-text-primary);
}
.run-overview__card-badge {
  margin-left: auto;
  font-size: 11px;
  font-weight: 600;
  color: var(--mc-text-tertiary);
  background: var(--mc-bg-sunken, #f3f4f6);
  border-radius: 8px;
  padding: 1px 7px;
}
.run-overview__timeline {
  list-style: none;
  padding: 0;
  margin: 0;
}
.run-overview__timeline-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 0;
  border-bottom: 1px solid var(--mc-border-light);
}
.run-overview__timeline-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--mc-text-primary);
  flex-shrink: 0;
}
.run-overview__timeline-dot.completed {
  background: var(--mc-success, #52c41a);
}
.run-overview__timeline-dot.awaiting_approval {
  background: var(--mc-warning, #ff9900);
}
.run-overview__timeline-dot.error {
  background: var(--mc-danger, #dc2626);
}
.run-overview__timeline-name {
  font-weight: 600;
  color: var(--mc-text-primary);
}
.run-overview__timeline-time {
  font-size: 10px;
  color: var(--mc-text-tertiary);
  margin-left: auto;
}
.run-overview__human-reason {
  margin: 8px 0;
  font-size: 11px;
  color: var(--mc-text-secondary);
}
.run-overview__human-label {
  font-weight: 600;
  color: var(--mc-text-primary);
}
.run-overview__human-text {
  color: var(--mc-text-primary);
  margin-left: 4px;
}
.run-overview__human-actions {
  margin-top: 8px;
  display: flex;
  gap: 6px;
}
.run-overview__human-btn {
  padding: 4px 10px;
  border-radius: 6px;
  font-size: 11px;
  cursor: pointer;
}
.run-overview__human-btn.is-primary {
  background: var(--mc-primary);
  color: white;
  border: none;
}
.run-overview__human-btn.is-primary:hover {
  background: var(--mc-primary, #2b579a);
}
.run-overview__human-btn:disabled {
  opacity: 0.5;
  cursor: not-allowed;
}
.run-overview__human-btn:hover {
  opacity: 0.8;
}
.run-overview__audit {
  margin-top: 12px;
}
.run-overview__audit-item {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 0;
  border-bottom: 1px solid var(--mc-border-light);
}
.run-overview__audit-item:last-child {
  border-bottom: none;
}
.run-overview__audit-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--mc-text-primary);
  flex-shrink: 0
}
.run-overview__audit-dot.is-ok {
  background: var(--mc-success, #52c41a);
}
.run-overview__audit-dot.is-awaiting {
  background: var(--mc-warning, #ff9900);
}
.run-overview__audit-name {
  color: var(--mc-text-primary);
  font-size: 11px;
}
.run-overview__empty {
  margin: 0;
  padding: 10px 0;
  font-size: 12px;
  color: var(--mc-text-quaternary, #c0bfbc);
  text-align: center;
}
.run-overview__empty.is-planning {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  color: var(--mc-primary);
}

.run-overview__subagents {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.run-overview__files {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.run-overview__file {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 5px 8px;
  border-radius: 6px;
  border: 1px solid var(--mc-border-light);
  background: var(--mc-bg-sunken, #f3f0ed);
  text-decoration: none;
  font-size: 12px;
  color: var(--mc-text-primary);
  transition: border-color 0.15s, background 0.15s;
}
.run-overview__file:hover {
  border-color: var(--mc-primary);
  background: var(--mc-bg-hover, #f0ece8);
}
.run-overview__file-icon {
  flex-shrink: 0;
  width: 16px;
  height: 16px;
  border-radius: 3px;
  background: var(--mc-text-quaternary, #c0bfbc);
}
.run-overview__file-icon.is-docx { background: #2b579a; }
.run-overview__file-icon.is-xlsx { background: #217346; }
.run-overview__file-icon.is-pptx { background: #d24726; }
.run-overview__file-icon.is-pdf { background: #db4437; }
.run-overview__file-icon.is-png,
.run-overview__file-icon.is-jpg,
.run-overview__file-icon.is-jpeg,
.run-overview__file-icon.is-gif,
.run-overview__file-icon.is-svg { background: #e8a33d; }
.run-overview__file-name {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

/* Flatten the reused PlanStepsPanel so it nests inside the card cleanly */
.run-overview__card :deep(.plan-panel) {
  margin: 0;
  border: none;
  border-radius: 0;
  overflow: visible;
}
.run-overview__card :deep(.plan-panel__header) {
  display: none;
}
.run-overview__card :deep(.plan-panel__body) {
  padding: 0;
}
.run-overview__card :deep(.plan-step__header) {
  padding: 5px 2px;
}
.run-overview__card :deep(.plan-step__result) {
  padding: 0 2px 6px 24px;
}
</style>