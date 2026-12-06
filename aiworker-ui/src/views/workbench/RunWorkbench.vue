<template>
  <div class="mc-page-shell">
    <div class="mc-page-frame">
      <div class="mc-page-inner wb-page">
        <div class="mc-page-header">
          <div>
            <div class="mc-page-kicker">{{ t('runWorkbench.kicker') }}</div>
            <h1 class="mc-page-title">{{ t('runWorkbench.title') }}</h1>
            <p class="mc-page-desc">{{ t('runWorkbench.desc') }}</p>
          </div>
          <div class="header-actions">
            <span v-if="isLive" class="wb-live">
              <span class="wb-live-dot"></span>{{ t('runWorkbench.live') }}
            </span>
            <button class="mc-btn mc-btn--ghost" @click="backToWorkflows">{{ t('runWorkbench.backToWorkflows') }}</button>
            <button class="mc-btn mc-btn--secondary" :disabled="loading" @click="reloadAll()">{{ t('runWorkbench.refresh') }}</button>
            <button v-if="canResume" class="mc-btn mc-btn--secondary" :disabled="busy" @click="resume('approved')">
              {{ t('runWorkbench.actions.resume') }}
            </button>
            <button v-if="canResume" class="mc-btn mc-btn--danger" :disabled="busy" @click="resume('rejected')">
              {{ t('runWorkbench.actions.reject') }}
            </button>
            <button v-if="canCancel" class="mc-btn mc-btn--danger" :disabled="busy" @click="cancelRun">
              {{ t('runWorkbench.actions.cancel') }}
            </button>
            <button v-if="isAdmin" class="mc-btn mc-btn--primary" :disabled="busy" @click="createCheckpoint">
              {{ t('runWorkbench.actions.createCheckpoint') }}
            </button>
          </div>
        </div>

        <div v-if="pageError" class="wb-error">{{ pageError }}</div>

        <template v-if="runDetail">
          <section class="wb-summary mc-surface-card">
            <div class="wb-summary-main">
              <span class="state-badge" :class="'state-' + runDetail.run.state">{{ runDetail.run.state }}</span>
              <span class="wb-run-id">#{{ runDetail.run.id }}</span>
              <span v-if="runDetail.run.errorMessage" class="wb-run-err">{{ runDetail.run.errorMessage }}</span>
            </div>
            <dl class="wb-stats">
              <div><dt>{{ t('runWorkbench.stats.workflow') }}</dt><dd>{{ runDetail.run.workflowId }} / r{{ runDetail.run.revisionId }}</dd></div>
              <div><dt>{{ t('runWorkbench.stats.started') }}</dt><dd>{{ formatTime(runDetail.run.startedAt) }}</dd></div>
              <div><dt>{{ t('runWorkbench.stats.completed') }}</dt><dd>{{ formatTime(runDetail.run.completedAt) }}</dd></div>
              <div><dt>{{ t('runWorkbench.stats.duration') }}</dt><dd>{{ duration }}</dd></div>
              <div><dt>{{ t('runWorkbench.stats.attempts') }}</dt><dd>{{ attempts.length }}</dd></div>
              <div><dt>{{ t('runWorkbench.stats.reworks') }}</dt><dd>{{ reworkCount }}</dd></div>
            </dl>
          </section>

          <nav class="wb-tabs">
            <button
              v-for="tab in tabs"
              :key="tab.key"
              class="wb-tab"
              :class="{ active: activeTab === tab.key }"
              @click="activeTab = tab.key"
            >{{ tab.label }}</button>
          </nav>

          <div class="wb-tab-body">
            <RunGraphPanel
              v-if="activeTab === 'graph'"
              :graph="displayGraph"
              :attempts="displayAttempts"
              :loading="loading"
              :error="displayGraphError"
              :live="isLive"
              :derived="graphIsDerived"
            />
            <RunTimelinePanel
              v-else-if="activeTab === 'timeline'"
              :attempts="attempts"
              :loading="loading"
            />
            <RunEventsPanel
              v-else-if="activeTab === 'events'"
              :run-id="runId"
            />
            <RunCheckpointsPanel
              v-else-if="activeTab === 'checkpoints'"
              ref="checkpointsRef"
              :run-id="runId"
            />
            <RunFilesPanel
              v-else-if="activeTab === 'files'"
              :run-id="runId"
            />
            <RunScmPanel
              v-else-if="activeTab === 'scm'"
              :run-id="runId"
            />
            <RunTerminalPanel
              v-else-if="activeTab === 'terminal' && isAdmin"
              :run-id="runId"
            />
          </div>
        </template>
        <McStateView
          v-else-if="loading"
          class="wb-loading"
          state="loading"
          :description="t('runWorkbench.loading')"
        />
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { mcConfirm } from '@/components/common/useConfirm'
import { mcToast } from '@/composables/useMcToast'
import McStateView from '@/components/common/McStateView.vue'
import {
  runWorkbenchApi,
  workflowApi,
  type RunAttempt,
  type RunDetail,
  type ResumeOutcome,
} from '@/api'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'
import { fallbackGraphFromSteps, statesFromRunSteps } from './graphLayout'
import type { RunGraph } from './types'
import RunGraphPanel from './components/RunGraphPanel.vue'
import RunTimelinePanel from './components/RunTimelinePanel.vue'
import RunEventsPanel from './components/RunEventsPanel.vue'
import RunCheckpointsPanel from './components/RunCheckpointsPanel.vue'
import RunFilesPanel from './components/RunFilesPanel.vue'
import RunScmPanel from './components/RunScmPanel.vue'
import RunTerminalPanel from './components/RunTerminalPanel.vue'

const route = useRoute()
const router = useRouter()
const { t } = useI18n()
const workspaceStore = useWorkspaceStore()

const runId = computed(() => String(route.params.runId ?? ''))
const isAdmin = computed(() => workspaceStore.isGlobalAdmin)

const runDetail = ref<RunDetail | null>(null)
const attempts = ref<RunAttempt[]>([])
const graph = ref<RunGraph | null>(null)
const graphError = ref('')
const pageError = ref('')
const loading = ref(false)
const busy = ref(false)
const activeTab = ref('graph')
const checkpointsRef = ref<{ reload: () => void } | null>(null)

const canResume = computed(() => runDetail.value?.run.state === 'paused' && !!runDetail.value?.activePause?.pauseToken)
const canCancel = computed(() => {
  const state = runDetail.value?.run.state
  return state === 'pending' || state === 'running' || state === 'paused'
})
const isLive = computed(() => {
  const state = runDetail.value?.run.state
  return state === 'pending' || state === 'running'
})
const reworkCount = computed(() => attempts.value.filter((a) => Number(a.reworkNo) > 0).length)
/** Legacy v1 runs have no DAG snapshot; rebuild a linear graph from recorded steps. */
const displayGraph = computed<RunGraph | null>(() => graph.value ?? fallbackGraphFromSteps(runDetail.value?.steps))
const displayGraphError = computed(() => (displayGraph.value ? '' : graphError.value))
const displayAttempts = computed(() =>
  attempts.value.length ? attempts.value : statesFromRunSteps(runDetail.value?.steps),
)
const graphIsDerived = computed(() => !graph.value && !!displayGraph.value)
const duration = computed(() => {
  const run = runDetail.value?.run
  if (!run?.startedAt) return '-'
  const end = run.completedAt ? new Date(run.completedAt).getTime() : Date.now()
  const start = new Date(run.startedAt).getTime()
  if (!Number.isFinite(start) || !Number.isFinite(end) || end < start) return '-'
  const secs = Math.round((end - start) / 1000)
  if (secs < 60) return `${secs}s`
  const mins = Math.floor(secs / 60)
  return `${mins}m ${secs % 60}s`
})

const tabs = computed(() => {
  const list = [
    { key: 'graph', label: t('runWorkbench.tabs.graph') },
    { key: 'timeline', label: t('runWorkbench.tabs.timeline') },
    { key: 'events', label: t('runWorkbench.tabs.events') },
    { key: 'checkpoints', label: t('runWorkbench.tabs.checkpoints') },
    { key: 'files', label: t('runWorkbench.tabs.files') },
    { key: 'scm', label: t('runWorkbench.tabs.scm') },
  ]
  if (isAdmin.value) list.push({ key: 'terminal', label: t('runWorkbench.tabs.terminal') })
  return list
})

function errorText(e: unknown): string {
  return (e as Error)?.message || String(e)
}

function formatTime(iso?: string | null) {
  if (!iso) return '-'
  return iso.replace('T', ' ').slice(0, 19)
}

let refreshing = false

async function reloadAll(silent = false) {
  if (!runId.value || refreshing) return
  refreshing = true
  if (!silent) {
    loading.value = true
    pageError.value = ''
    graphError.value = ''
  }
  const currentRunId = runId.value
  try {
    const [detailResult, attemptsResult, graphResult] = await Promise.allSettled([
      workflowApi.runDetail(currentRunId),
      runWorkbenchApi.attempts(currentRunId),
      runWorkbenchApi.graph(currentRunId),
    ])
    if (currentRunId !== runId.value) return

    if (detailResult.status === 'fulfilled') {
      runDetail.value = detailResult.value.data as unknown as RunDetail
      pageError.value = ''
    } else if (!silent || !runDetail.value) {
      runDetail.value = null
      pageError.value = t('runWorkbench.loadFailed', { msg: errorText(detailResult.reason) })
      loading.value = false
      return
    }

    if (attemptsResult.status === 'fulfilled') {
      attempts.value = (attemptsResult.value.data as RunAttempt[]) ?? []
    } else if (!silent) {
      attempts.value = []
    }

    if (graphResult.status === 'fulfilled') {
      graph.value = (graphResult.value.data ?? graphResult.value) as RunGraph
      graphError.value = ''
    } else if (!silent) {
      graph.value = null
      graphError.value = errorText(graphResult.reason)
    }
  } finally {
    refreshing = false
    loading.value = false
  }
}

const POLL_MS = 2000
let pollTimer: ReturnType<typeof setInterval> | null = null

function startPolling() {
  stopPolling()
  pollTimer = setInterval(() => {
    if (document.visibilityState === 'visible') void reloadAll(true)
  }, POLL_MS)
}

function stopPolling() {
  if (pollTimer) {
    clearInterval(pollTimer)
    pollTimer = null
  }
}

function onVisibilityChange() {
  if (document.visibilityState === 'visible' && isLive.value) void reloadAll(true)
}

async function resume(outcome: ResumeOutcome) {
  const token = runDetail.value?.activePause?.pauseToken
  if (!token) return
  const ok = await mcConfirm({
    title: t('runWorkbench.actions.resumeConfirmTitle'),
    message: t('runWorkbench.actions.resumeConfirmMessage', { outcome }),
    confirmText: t('runWorkbench.actions.resume'),
  })
  if (!ok) return
  busy.value = true
  try {
    await workflowApi.resumeRun(runId.value, token, outcome)
    mcToast.success(t('runWorkbench.actions.resumeOk', { outcome }))
    await reloadAll()
  } catch (e) {
    mcToast.error(t('runWorkbench.actions.resumeFailed', { msg: errorText(e) }))
  } finally {
    busy.value = false
  }
}

async function cancelRun() {
  const ok = await mcConfirm({
    title: t('runWorkbench.actions.cancelConfirmTitle'),
    message: t('runWorkbench.actions.cancelConfirmMessage', { id: runId.value }),
    confirmText: t('runWorkbench.actions.cancel'),
    tone: 'danger',
  })
  if (!ok) return
  busy.value = true
  try {
    await runWorkbenchApi.cancel(runId.value)
    mcToast.success(t('runWorkbench.actions.cancelOk'))
    await reloadAll()
  } catch (e) {
    mcToast.error(t('runWorkbench.actions.cancelFailed', { msg: errorText(e) }))
  } finally {
    busy.value = false
  }
}

async function createCheckpoint() {
  busy.value = true
  try {
    await runWorkbenchApi.createCheckpoint(runId.value)
    mcToast.success(t('runWorkbench.actions.checkpointOk'))
    checkpointsRef.value?.reload()
  } catch (e) {
    mcToast.error(t('runWorkbench.actions.checkpointFailed', { msg: errorText(e) }))
  } finally {
    busy.value = false
  }
}

function backToWorkflows() {
  router.push('/settings/workflows')
}

watch(runId, () => {
  runDetail.value = null
  attempts.value = []
  graph.value = null
  void reloadAll()
})

watch(isLive, (live) => {
  if (live) startPolling()
  else stopPolling()
})

onMounted(async () => {
  document.addEventListener('visibilitychange', onVisibilityChange)
  await reloadAll()
  if (isLive.value) startPolling()
})

onBeforeUnmount(() => {
  document.removeEventListener('visibilitychange', onVisibilityChange)
  stopPolling()
})
</script>

<style scoped>
.wb-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
  min-height: 0;
  flex: 1;
}
.wb-page :deep(.mc-page-header) {
  align-items: center;
  margin-bottom: 6px;
  flex-shrink: 0;
}
.header-actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
  align-self: center;
  align-items: center;
}
.wb-live {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 11px;
  color: var(--mc-primary);
}
.wb-live-dot {
  width: 7px;
  height: 7px;
  border-radius: var(--mc-radius-full);
  background: var(--mc-primary);
  animation: wb-live-blink 1.4s ease-in-out infinite;
}
@keyframes wb-live-blink {
  0%, 100% { opacity: 1; }
  50% { opacity: 0.35; }
}
.wb-error {
  padding: 10px 12px;
  border-radius: var(--mc-radius-md);
  font-size: 13px;
  color: var(--mc-danger);
  background: var(--mc-danger-bg);
  border: 1px solid var(--mc-danger-border);
}
.wb-summary {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 14px;
  padding: 12px 14px;
}
.wb-summary:hover {
  box-shadow: var(--mc-shadow-soft);
}
.wb-summary-main {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.wb-run-id {
  font-weight: 600;
}
.wb-run-err {
  font-size: 12px;
  color: var(--mc-danger);
}
.state-badge {
  text-transform: uppercase;
  font-size: 10px;
  letter-spacing: 0.04em;
  padding: 2px 8px;
  border-radius: var(--mc-radius-sm);
  background: var(--mc-bg-muted);
  color: var(--mc-text-secondary);
}
.state-badge.state-succeeded { background: var(--mc-success-bg); color: var(--mc-success); }
.state-badge.state-failed { background: var(--mc-danger-bg); color: var(--mc-danger); }
.state-badge.state-paused { background: var(--mc-warning-bg); color: var(--mc-warning); }
.state-badge.state-running { background: var(--mc-primary-bg); color: var(--mc-primary); }
.state-badge.state-cancelled,
.state-badge.state-skipped { background: var(--mc-bg-muted); color: var(--mc-text-tertiary); }
.wb-stats {
  display: flex;
  flex-wrap: wrap;
  gap: 8px 20px;
  margin: 0;
}
.wb-stats div {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.wb-stats dt {
  font-size: 10px;
  text-transform: uppercase;
  letter-spacing: 0.04em;
  opacity: 0.6;
}
.wb-stats dd {
  margin: 0;
  font-size: 13px;
  font-weight: 500;
}
.wb-tabs {
  display: flex;
  gap: 4px;
  flex-wrap: wrap;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--mc-border);
}
.wb-tab {
  padding: 6px 14px;
  border: none;
  background: transparent;
  color: inherit;
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  border-radius: var(--mc-radius-sm);
  opacity: 0.7;
}
.wb-tab:hover { background: var(--mc-bg-hover); opacity: 1; }
.wb-tab:focus-visible { outline: 2px solid var(--mc-primary); outline-offset: 2px; }
.wb-tab.active { opacity: 1; background: var(--mc-primary-bg); color: var(--mc-primary); }
.wb-tab-body {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.wb-loading {
  margin: 24px auto;
}
</style>
