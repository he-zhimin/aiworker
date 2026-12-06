<template>
  <div class="history-panel">
    <McStateView v-if="loading" state="loading" :title="t('common.loading')" />

    <McStateView
      v-else-if="loadError"
      state="error"
      :description="loadError"
      :retry-text="t('common.retry')"
      @retry="refresh"
    />

    <McStateView
      v-else-if="!runs.length"
      state="empty"
      :title="t('scheduler.history.empty')"
      :description="t('scheduler.history.emptyDesc')"
    />

    <div v-else class="table-wrap mc-table-container">
      <table class="data-table">
        <colgroup>
          <col style="width: 26%; min-width: 180px" />
          <col style="width: 12%; min-width: 96px" />
          <col style="width: 14%; min-width: 110px" />
          <col style="width: 20%; min-width: 150px" />
          <col style="width: 14%; min-width: 100px" />
          <col style="width: 14%; min-width: 90px" />
        </colgroup>
        <thead>
          <tr>
            <th>{{ t('scheduler.history.columns.job') }}</th>
            <th>{{ t('scheduler.history.columns.trigger') }}</th>
            <th>{{ t('scheduler.history.columns.status') }}</th>
            <th>{{ t('scheduler.history.columns.startedAt') }}</th>
            <th>{{ t('scheduler.history.columns.duration') }}</th>
            <th>{{ t('scheduler.history.columns.tokens') }}</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="run in runs" :key="run.id" class="data-row">
            <td>
              <div class="job-name" :title="jobName(run.cronJobId)">{{ jobName(run.cronJobId) }}</div>
              <div v-if="run.errorMessage" class="run-error" :title="run.errorMessage">
                {{ run.errorMessage }}
              </div>
            </td>
            <td>
              <span class="trigger-pill" :class="'trigger-' + (run.triggerType || 'scheduled')">
                {{ triggerLabel(run.triggerType) }}
              </span>
            </td>
            <td>
              <span class="status-badge" :class="'status-' + (run.status || 'running')">
                {{ statusLabel(run.status) }}
              </span>
            </td>
            <td class="time-cell" :title="formatTime(run.startedAt)">{{ formatTime(run.startedAt) }}</td>
            <td class="time-cell">{{ formatDuration(run.startedAt, run.finishedAt) }}</td>
            <td class="time-cell">{{ run.tokenUsage != null ? run.tokenUsage : '-' }}</td>
          </tr>
        </tbody>
      </table>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { dashboardApi } from '@/api'
import { useCronJobStore } from '@/stores/useCronJobStore'
import McStateView from '@/components/common/McStateView.vue'

/** One row of cron run history, mirroring the backend CronJobRunEntity. */
interface CronJobRun {
  id: string | number
  cronJobId: string | number
  conversationId?: string
  status?: string
  triggerType?: string
  startedAt?: string
  finishedAt?: string
  errorMessage?: string
  tokenUsage?: number | null
}

const { t } = useI18n()
const store = useCronJobStore()

// Report the run count up to the Scheduler shell for the tab badge.
const emit = defineEmits<{ count: [number] }>()

const runs = ref<CronJobRun[]>([])
const loading = ref(false)
const loadError = ref('')

async function refresh() {
  loading.value = true
  loadError.value = ''
  try {
    // The cron job list resolves run.cronJobId to a human-readable name.
    if (!store.jobs.length) await store.fetchJobs()
    const res: any = await dashboardApi.recentRuns(50)
    runs.value = (res?.data || res || []) as CronJobRun[]
  } catch (e: any) {
    runs.value = []
    loadError.value = e?.message || String(e)
  } finally {
    loading.value = false
  }
}

// Resolve a run's cron job id to its name. Compared as strings so 19-digit
// Snowflake ids never lose precision through a Number coercion.
function jobName(cronJobId: string | number): string {
  const match = store.jobs.find((j) => String(j.id) === String(cronJobId))
  return match?.name || t('scheduler.history.unknownJob', { id: cronJobId })
}

function statusLabel(status?: string): string {
  const key = `scheduler.history.status.${status || 'running'}`
  const localized = t(key, '')
  return localized && localized !== key ? localized : (status || '-')
}

function triggerLabel(type?: string): string {
  const key = `scheduler.history.triggerType.${type || 'scheduled'}`
  const localized = t(key, '')
  return localized && localized !== key ? localized : (type || '-')
}

function formatTime(datetime?: string): string {
  if (!datetime) return '-'
  try {
    const d = new Date(datetime)
    return isNaN(d.getTime()) ? datetime : d.toLocaleString()
  } catch {
    return datetime
  }
}

// Compact run duration: ms / s / "Nm Ns" / "Nh Nm". A run still in flight
// (no finishedAt) shows an em dash rather than a misleading zero.
function formatDuration(start?: string, end?: string): string {
  if (!start || !end) return '—'
  const ms = new Date(end).getTime() - new Date(start).getTime()
  if (isNaN(ms) || ms < 0) return '—'
  if (ms < 1000) return `${ms}ms`
  const totalSec = Math.floor(ms / 1000)
  if (totalSec < 60) return `${totalSec}s`
  const min = Math.floor(totalSec / 60)
  const sec = totalSec % 60
  if (min < 60) return sec ? `${min}m ${sec}s` : `${min}m`
  const hour = Math.floor(min / 60)
  return `${hour}h ${min % 60}m`
}

onMounted(refresh)
watch(() => runs.value.length, (n) => emit('count', n), { immediate: true })

// The Scheduler shell owns the "Refresh" header button for this tab.
defineExpose({ refresh })
</script>

<style scoped>
.history-panel {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.table-wrap {
  width: 100%;
  overflow-x: auto;
  overflow-y: hidden;
}

.data-table { width: 100%; table-layout: fixed; border-collapse: collapse; }
.data-table th {
  position: sticky;
  top: 0;
  z-index: 1;
  padding: 12px 16px;
  text-align: left;
  font-size: 11px;
  font-weight: 700;
  color: var(--mc-text-secondary);
  text-transform: uppercase;
  letter-spacing: 0.08em;
  background: var(--mc-bg-muted);
  border-bottom: 1px solid var(--mc-border);
  white-space: nowrap;
}
.data-row { border-bottom: 1px solid var(--mc-border-light); transition: background 0.1s; }
.data-row:hover { background: var(--mc-bg-sunken); }
.data-row:last-child { border-bottom: none; }
.data-table td { padding: 14px 16px; font-size: 14px; color: var(--mc-text-primary); vertical-align: top; }

.job-name {
  font-weight: 600;
  color: var(--mc-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.run-error {
  margin-top: 4px;
  font-size: 12px;
  line-height: 1.4;
  color: var(--mc-danger);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.time-cell { font-size: 13px; color: var(--mc-text-secondary); }

.trigger-pill,
.status-badge {
  display: inline-flex;
  align-items: center;
  padding: 3px 10px;
  border-radius: 999px;
  font-size: 12px;
  font-weight: 600;
  white-space: nowrap;
}
.trigger-pill { background: var(--mc-bg-sunken); color: var(--mc-text-secondary); }
.trigger-manual { background: var(--mc-primary-bg); color: var(--mc-primary); }

.status-running { background: var(--run-history-panel-status-running-bg); color: var(--run-history-panel-status-running-text); }
.status-completed,
.status-succeeded { background: var(--run-history-panel-status-completed-status-succeeded-bg); color: var(--run-history-panel-status-completed-status-succeeded-text); }
.status-failed { background: var(--run-history-panel-status-failed-bg); color: var(--run-history-panel-status-failed-text); }
</style>
