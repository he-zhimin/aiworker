<script setup lang="ts">
import { ref, computed, onMounted, onBeforeUnmount } from 'vue'
import { Connection, Loading, Expand, Fold, Aim, Files, Tools, UserFilled, Document, ArrowRight, CircleCheck, CircleClose, Warning } from '@element-plus/icons-vue'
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
  /** Session-level stickiness from the host rail: once this conversation has
   *  shown an overview, keep the panel mounted across turns (a fresh empty
   *  assistant placeholder would otherwise unmount it and cause flicker). */
  keepVisible?: boolean
}>()

const { getToolLabel } = useToolLabel()

const collapsed = defineModel<boolean>('collapsed', { default: false })
const collapsedSections = ref<Record<string, boolean>>({})
const toolLimit = ref(8)

function isSectionOpen(section: string): boolean {
  return !collapsedSections.value[section]
}

function toggleSection(section: string): void {
  collapsedSections.value[section] = isSectionOpen(section)
}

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
  time?: number | string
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

const visibleToolTimeline = computed(() =>
  toolLimit.value ? toolTimeline.value.slice(-toolLimit.value) : toolTimeline.value,
)

const taskStatusLabel = computed(() => {
  const status = latestAssistant.value?.status
  if (status === 'completed') return 'chat.runOverview.completed'
  if (status === 'failed') return 'chat.runOverview.failed'
  if (status === 'interrupted') return 'chat.runOverview.interrupted'
  if (status === 'awaiting_approval') return 'chat.runOverview.awaitingApproval'
  return 'chat.runOverview.running'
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

/** Keep the rail mounted for every running agent, even before its first tool call. */
const showPanel = computed(() =>
  hasContent.value || props.isGenerating || !!props.keepVisible,
)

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
function formatTime(ts?: number | string): string {
  if (ts == null || ts === '') return ''
  const date = new Date(typeof ts === 'string' ? Number(ts) : ts)
  if (Number.isNaN(date.getTime())) return ''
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
      type="button"
      class="run-overview__rail"
      :aria-label="$t('chat.runOverview.expand')"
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
        <div class="run-overview__heading">
          <div class="run-overview__title-row">
            <span class="run-overview__title">{{ $t('chat.runOverview.taskMonitor') }}</span>
            <span v-if="latestAssistant && latestAssistant.id" class="run-overview__task-id">#{{ String(latestAssistant.id).slice(-6) }}</span>
            <span class="run-overview__status" :class="latestAssistant?.status || 'running'">
              <span class="run-overview__status-dot"></span>{{ $t(taskStatusLabel) }}
            </span>
          </div>
          <p class="run-overview__subtitle">{{ $t('chat.runOverview.subtitle') }}</p>
        </div>
        <button
          type="button"
          class="run-overview__collapse"
          :aria-label="$t('chat.runOverview.collapse')"
          :title="$t('chat.runOverview.collapse')"
          @click="collapsed = true"
        ><el-icon :size="16"><Fold /></el-icon></button>
      </header>

      <div class="run-overview__summary" :class="{ 'has-progress': !!planProgress }">
        <div class="run-overview__summary-item">
          <span class="run-overview__summary-value">{{ toolTimeline.length }}</span>
          <span class="run-overview__summary-label">{{ $t('chat.runOverview.tools') }}</span>
        </div>
        <div class="run-overview__summary-item">
          <span class="run-overview__summary-value">{{ subagentNodes.length }}</span>
          <span class="run-overview__summary-label">{{ $t('chat.runOverview.subagents') }}</span>
        </div>
        <div class="run-overview__summary-item">
          <span class="run-overview__summary-value">{{ generatedFiles.length }}</span>
          <span class="run-overview__summary-label">{{ $t('chat.runOverview.files') }}</span>
        </div>
        <div v-if="planProgress" class="run-overview__summary-item is-progress">
          <span class="run-overview__summary-value">{{ planProgress }}</span>
          <span class="run-overview__summary-label">{{ $t('chat.runOverview.plan') }}</span>
        </div>
      </div>

      <div class="run-overview__body">
        <!-- Plan card -->
        <section class="run-overview__card" data-section="plan">
          <button
            type="button"
            class="run-overview__card-head"
            data-section-toggle="plan"
            :aria-expanded="isSectionOpen('plan')"
            :aria-controls="'run-overview-plan-body'"
            @click="toggleSection('plan')"
          >
            <span class="run-overview__card-icon is-plan"><el-icon :size="13"><Aim /></el-icon></span>
            <span class="run-overview__card-title">{{ $t('chat.runOverview.plan') }}</span>
            <span v-if="planProgress" class="run-overview__card-badge">{{ planProgress }}</span>
            <el-icon class="run-overview__section-chevron" :class="{ 'is-open': isSectionOpen('plan') }" :size="14"><ArrowRight /></el-icon>
          </button>
          <div v-if="isSectionOpen('plan')" id="run-overview-plan-body" class="run-overview__plan-body">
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
          </div>
        </section>

        <!-- Sub-agents card -->
        <section class="run-overview__card" data-section="subagents">
          <button
            type="button"
            class="run-overview__card-head"
            data-section-toggle="subagents"
            :aria-expanded="isSectionOpen('subagents')"
            aria-controls="run-overview-subagents-body"
            @click="toggleSection('subagents')"
          >
            <span class="run-overview__card-icon is-sub"><el-icon :size="13"><Connection /></el-icon></span>
            <span class="run-overview__card-title">{{ $t('chat.runOverview.subagents') }}</span>
            <span v-if="runningSubagents" class="run-overview__card-badge is-live">
              {{ runningSubagents }} {{ $t('chat.runOverview.running') }}
            </span>
            <el-icon class="run-overview__section-chevron" :class="{ 'is-open': isSectionOpen('subagents') }" :size="14"><ArrowRight /></el-icon>
          </button>
          <div v-if="isSectionOpen('subagents')" id="run-overview-subagents-body">
            <div v-if="subagentNodes.length" class="run-overview__subagents">
              <DelegationNodeView
                v-for="node in subagentNodes"
                :key="node.subagentId"
                :node="node"
              />
            </div>
            <p v-else class="run-overview__empty">{{ $t('chat.runOverview.noSubagents') }}</p>
          </div>
        </section>

        <!-- Generated files card -->
        <section v-if="generatedFiles.length" class="run-overview__card" data-section="files">
          <button
            type="button"
            class="run-overview__card-head"
            data-section-toggle="files"
            :aria-expanded="isSectionOpen('files')"
            aria-controls="run-overview-files-body"
            @click="toggleSection('files')"
          >
            <span class="run-overview__card-icon is-file"><el-icon :size="13"><Files /></el-icon></span>
            <span class="run-overview__card-title">{{ $t('chat.runOverview.files') }}</span>
            <span class="run-overview__card-badge">{{ generatedFiles.length }}</span>
            <el-icon class="run-overview__section-chevron" :class="{ 'is-open': isSectionOpen('files') }" :size="14"><ArrowRight /></el-icon>
          </button>
          <div v-if="isSectionOpen('files')" id="run-overview-files-body" class="run-overview__files">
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
        <section v-if="toolTimeline.length" class="run-overview__card" data-section="tools">
          <button
            type="button"
            class="run-overview__card-head"
            data-section-toggle="tools"
            :aria-expanded="isSectionOpen('tools')"
            aria-controls="run-overview-tools-body"
            @click="toggleSection('tools')"
          >
            <span class="run-overview__card-icon is-tool"><el-icon :size="13"><Tools /></el-icon></span>
            <span class="run-overview__card-title">{{ $t('chat.runOverview.tools') }}</span>
            <span class="run-overview__card-badge">{{ toolTimeline.length }}</span>
            <el-icon class="run-overview__section-chevron" :class="{ 'is-open': isSectionOpen('tools') }" :size="14"><ArrowRight /></el-icon>
          </button>
          <div v-if="isSectionOpen('tools')" id="run-overview-tools-body">
            <ol class="run-overview__timeline">
              <li
                v-for="entry in visibleToolTimeline"
                :key="entry.id"
                class="run-overview__timeline-item"
                :class="entry.status"
              >
                <span class="run-overview__timeline-dot">
                  <el-icon v-if="entry.status === 'completed'" :size="12"><CircleCheck /></el-icon>
                  <el-icon v-else-if="entry.status === 'error'" :size="12"><CircleClose /></el-icon>
                  <el-icon v-else-if="entry.status === 'awaiting_approval'" :size="12"><Warning /></el-icon>
                  <el-icon v-else :size="12"><Loading class="is-loading" /></el-icon>
                </span>
                <span class="run-overview__timeline-name">{{ entry.name }}</span>
                <span class="run-overview__timeline-time">{{ formatTime(entry.time) }}</span>
              </li>
            </ol>
            <button
              v-if="toolTimeline.length > 8"
              type="button"
              class="run-overview__tools-more"
              @click="toolLimit = toolLimit ? 0 : 8"
            >
              {{ toolLimit ? $t('chat.runOverview.viewAllTools', { count: toolTimeline.length }) : $t('chat.runOverview.showRecentTools') }}
              <el-icon :class="{ 'is-flipped': !toolLimit }" :size="12"><ArrowRight /></el-icon>
            </button>
          </div>
        </section>

        <!-- Human handoff card -->
        <section class="run-overview__card is-human" :class="{ 'is-active': humanHandoff }" data-section="human">
          <button
            type="button"
            class="run-overview__card-head"
            data-section-toggle="human"
            :aria-expanded="isSectionOpen('human')"
            aria-controls="run-overview-human-body"
            @click="toggleSection('human')"
          >
            <span class="run-overview__card-icon is-human"><el-icon :size="13"><UserFilled /></el-icon></span>
            <span class="run-overview__card-title">{{ $t('chat.runOverview.human') }}</span>
            <span v-if="humanHandoff" class="run-overview__card-badge is-waiting">
              {{ $t('chat.runOverview.waitingHuman') }}
            </span>
            <el-icon class="run-overview__section-chevron" :class="{ 'is-open': isSectionOpen('human') }" :size="14"><ArrowRight /></el-icon>
          </button>
          <div v-if="isSectionOpen('human')" id="run-overview-human-body">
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
          </div>
        </section>

        <!-- Audit log preview -->
        <section v-if="auditEntries.length" class="run-overview__card" data-section="audit">
          <button
            type="button"
            class="run-overview__card-head"
            data-section-toggle="audit"
            :aria-expanded="isSectionOpen('audit')"
            aria-controls="run-overview-audit-body"
            @click="toggleSection('audit')"
          >
            <span class="run-overview__card-icon is-audit"><el-icon :size="13"><Document /></el-icon></span>
            <span class="run-overview__card-title">{{ $t('chat.runOverview.audit') }}</span>
            <span class="run-overview__card-badge">{{ auditEntries.length }}</span>
            <el-icon class="run-overview__section-chevron" :class="{ 'is-open': isSectionOpen('audit') }" :size="14"><ArrowRight /></el-icon>
          </button>
          <ul v-if="isSectionOpen('audit')" id="run-overview-audit-body" class="run-overview__audit">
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
  background: var(--mc-bg-muted);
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
  box-shadow: -4px 0 24px var(--run-overview-panel-run-overview-is-narrow-shadow);
}
.run-overview__backdrop {
  position: fixed;
  inset: 0;
  z-index: 1999;
  background: var(--run-overview-panel-run-overview-backdrop-bg);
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
.run-overview__rail:focus-visible,
.run-overview__collapse:focus-visible {
  outline: 2px solid var(--mc-primary);
  outline-offset: 2px;
}
.run-overview__rail-badge {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  font-size: 11px;
  font-weight: 600;
  color: var(--mc-text-secondary);
  background: var(--mc-bg-sunken);
  border: 1px solid var(--mc-border-light);
  border-radius: 10px;
  padding: 1px 6px;
}
.run-overview__rail-badge.is-sub {
  color: var(--mc-primary);
}
.run-overview__rail-badge.is-file {
  color: var(--mc-success);
}
.run-overview__rail-live {
  color: var(--mc-primary);
}

.run-overview__header {
  display: flex;
  align-items: flex-start;
  gap: 12px;
  padding: 18px 16px 14px;
  flex-shrink: 0;
  background: linear-gradient(135deg, var(--mc-primary-soft), transparent 72%);
  border-bottom: 1px solid var(--mc-border-light);
}
.run-overview__heading {
  min-width: 0;
  flex: 1;
}
.run-overview__title-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 7px;
}
.run-overview__title {
  font-weight: 700;
  font-size: 15px;
  letter-spacing: -0.01em;
  color: var(--mc-text-primary);
}
.run-overview__task-id {
  font-size: 10px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  color: var(--mc-text-tertiary);
  background: var(--mc-bg-sunken);
  border-radius: 5px;
  padding: 2px 5px;
}
.run-overview__subtitle {
  margin: 6px 0 0;
  font-size: 11px;
  line-height: 1.5;
  color: var(--mc-text-secondary);
}
.run-overview__status {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 10px;
  font-weight: 600;
  padding: 2px 7px;
  border-radius: 999px;
  white-space: nowrap;
}
.run-overview__status-dot {
  width: 5px;
  height: 5px;
  border-radius: 50%;
  background: currentColor;
}
.run-overview__status.running {
  background: var(--run-overview-panel-run-overview-status-running-bg);
  color: var(--mc-primary);
  border: 1px solid var(--run-overview-panel-run-overview-status-running-border);
}
.run-overview__status.awaiting_approval {
  background: var(--mc-warning-bg);
  color: var(--mc-warning);
  border: 1px solid var(--mc-border-warning);
}
.run-overview__status.interrupted,
.run-overview__status.failed {
  background: var(--mc-danger-bg);
  color: var(--mc-danger);
  border: 1px solid var(--mc-danger-border);
}
.run-overview__status.completed {
  background: var(--mc-success-bg);
  color: var(--mc-success);
  border: 1px solid color-mix(in srgb, var(--mc-success) 24%, transparent);
}
.run-overview__live {
  color: var(--mc-primary);
}
.run-overview__collapse {
  margin-left: auto;
  border: 1px solid transparent;
  background: transparent;
  cursor: pointer;
  color: var(--mc-text-tertiary);
  display: flex;
  align-items: center;
  justify-content: center;
  width: 28px;
  height: 28px;
  padding: 0;
  border-radius: 7px;
  transition: color 0.15s, background 0.15s, border-color 0.15s;
}
.run-overview__collapse:hover {
  color: var(--mc-text-primary);
  background: var(--mc-bg-elevated);
  border-color: var(--mc-border);
}

.run-overview__summary {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 1px;
  margin: 12px 14px 0;
  overflow: hidden;
  flex-shrink: 0;
  background: var(--mc-border-light);
  border: 1px solid var(--mc-border-light);
  border-radius: 10px;
}
.run-overview__summary.has-progress {
  grid-template-columns: repeat(4, minmax(0, 1fr));
}
.run-overview__summary-item {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 3px;
  padding: 10px 4px 9px;
  background: var(--mc-bg-elevated);
}
.run-overview__summary-value {
  font-size: 16px;
  line-height: 1.1;
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  color: var(--mc-text-primary);
}
.run-overview__summary-label {
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 10px;
  color: var(--mc-text-tertiary);
}
.run-overview__summary-item.is-progress .run-overview__summary-value {
  color: var(--mc-primary);
}

.run-overview__body {
  flex: 1;
  overflow-y: auto;
  overscroll-behavior: contain;
  scrollbar-width: thin;
  scrollbar-color: var(--mc-border-strong) transparent;
  padding: 12px 14px 20px;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.run-overview__body::-webkit-scrollbar {
  width: 6px;
}
.run-overview__body::-webkit-scrollbar-thumb {
  background: var(--mc-border-strong);
  border-radius: 999px;
}
.run-overview__body::-webkit-scrollbar-track {
  background: transparent;
}

/* Card wrapper for each section — white surface on the muted rail */
.run-overview__card {
  background: var(--mc-bg-elevated);
  border: 1px solid var(--mc-border-light);
  border-radius: 10px;
  padding: 4px 12px 8px;
  transition: border-color 0.15s, box-shadow 0.15s;
}
.run-overview__card:hover {
  border-color: var(--mc-border);
  box-shadow: 0 3px 12px color-mix(in srgb, var(--mc-text-primary) 5%, transparent);
}
.run-overview__card.is-human.is-active {
  border-color: color-mix(in srgb, var(--mc-warning) 36%, var(--mc-border));
  background: color-mix(in srgb, var(--mc-warning-bg) 34%, var(--mc-bg-elevated));
}
.run-overview__card-head {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 8px;
  min-height: 38px;
  margin: 0;
  padding: 4px 0;
  border: 0;
  background: transparent;
  color: inherit;
  font: inherit;
  text-align: left;
  cursor: pointer;
  border-radius: 6px;
}
.run-overview__card-head:focus-visible,
.run-overview__tools-more:focus-visible,
.run-overview__file:focus-visible,
.run-overview__human-btn:focus-visible {
  outline: 2px solid var(--mc-primary);
  outline-offset: 2px;
}
.run-overview__card-icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 25px;
  height: 25px;
  flex-shrink: 0;
  border-radius: 7px;
  border: 1px solid transparent;
  color: var(--mc-text-secondary);
  background: var(--mc-bg-sunken);
}
.run-overview__card-icon.is-plan {
  color: var(--mc-primary);
  background: var(--mc-primary-soft);
}
.run-overview__card-icon.is-sub {
  color: var(--mc-primary);
  background: var(--mc-primary-soft);
}
.run-overview__card-icon.is-tool {
  color: var(--mc-primary);
  background: var(--mc-primary-soft);
}
.run-overview__card-icon.is-file {
  color: var(--mc-success);
  background: var(--mc-success-bg);
}
.run-overview__card-icon.is-human {
  color: var(--mc-warning);
  background: var(--mc-warning-bg);
}
.run-overview__card-icon.is-audit {
  color: var(--mc-text-secondary);
  background: var(--mc-bg-sunken);
}
.run-overview__card-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--mc-text-primary);
}
.run-overview__card-badge {
  margin-left: 0;
  font-size: 10px;
  font-weight: 600;
  font-variant-numeric: tabular-nums;
  color: var(--mc-text-secondary);
  background: var(--mc-bg-sunken);
  border-radius: 6px;
  padding: 2px 6px;
  white-space: nowrap;
}
.run-overview__card-badge.is-live,
.run-overview__card-badge.is-waiting {
  color: var(--mc-primary);
  background: var(--mc-primary-soft);
}
.run-overview__section-chevron {
  margin-left: auto;
  flex-shrink: 0;
  color: var(--mc-text-tertiary);
  transform: rotate(0deg);
  transition: transform 0.18s ease;
}
.run-overview__section-chevron.is-open {
  transform: rotate(90deg);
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
  min-height: 34px;
  padding: 6px 2px;
  border-bottom: 1px solid var(--mc-border-light);
}
.run-overview__timeline-item:last-child {
  border-bottom: none;
}
.run-overview__timeline-dot {
  width: 18px;
  height: 18px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  border-radius: 50%;
  color: var(--mc-text-tertiary);
  background: var(--mc-bg-sunken);
}
.run-overview__timeline-item.completed .run-overview__timeline-dot {
  color: var(--mc-success);
  background: var(--mc-success-bg);
}
.run-overview__timeline-item.awaiting_approval .run-overview__timeline-dot {
  color: var(--mc-warning);
  background: var(--mc-warning-bg);
}
.run-overview__timeline-item.error .run-overview__timeline-dot {
  color: var(--mc-danger);
  background: var(--mc-danger-bg);
}
.run-overview__timeline-name {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 11px;
  font-weight: 500;
  color: var(--mc-text-primary);
}
.run-overview__timeline-time {
  flex-shrink: 0;
  font-size: 10px;
  font-variant-numeric: tabular-nums;
  color: var(--mc-text-tertiary);
  margin-left: auto;
}
.run-overview__tools-more {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  width: 100%;
  margin-top: 6px;
  padding: 7px 8px;
  border: 1px dashed var(--mc-border);
  border-radius: 7px;
  background: var(--mc-bg-sunken);
  color: var(--mc-text-secondary);
  font-size: 11px;
  cursor: pointer;
  transition: color 0.15s, border-color 0.15s, background 0.15s;
}
.run-overview__tools-more:hover {
  color: var(--mc-primary);
  border-color: var(--mc-primary);
  background: var(--mc-primary-soft);
}
.run-overview__tools-more .is-flipped {
  transform: rotate(-90deg);
}
.run-overview__plan-body {
  padding-bottom: 3px;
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
  background: var(--mc-primary);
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
  background: var(--mc-success);
}
.run-overview__audit-dot.is-awaiting {
  background: var(--mc-warning);
}
.run-overview__audit-name {
  color: var(--mc-text-primary);
  font-size: 11px;
}
.run-overview__empty {
  margin: 0;
  padding: 10px 0;
  font-size: 12px;
  color: var(--mc-text-quaternary);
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
  background: var(--mc-bg-sunken);
  text-decoration: none;
  font-size: 12px;
  color: var(--mc-text-primary);
  transition: border-color 0.15s, background 0.15s;
}
.run-overview__file:hover {
  border-color: var(--mc-primary);
  background: var(--mc-bg-hover);
}
.run-overview__file-icon {
  flex-shrink: 0;
  width: 16px;
  height: 16px;
  border-radius: 3px;
  background: var(--mc-text-quaternary);
}
.run-overview__file-icon.is-docx { background: var(--run-overview-panel-run-overview-file-icon-is-docx-bg); }
.run-overview__file-icon.is-xlsx { background: var(--run-overview-panel-run-overview-file-icon-is-xlsx-bg); }
.run-overview__file-icon.is-pptx { background: var(--run-overview-panel-run-overview-file-icon-is-pptx-bg); }
.run-overview__file-icon.is-pdf { background: var(--run-overview-panel-run-overview-file-icon-is-pdf-bg); }
.run-overview__file-icon.is-png,
.run-overview__file-icon.is-jpg,
.run-overview__file-icon.is-jpeg,
.run-overview__file-icon.is-gif,
.run-overview__file-icon.is-svg { background: var(--run-overview-panel-run-overview-file-icon-is-png-bg); }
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