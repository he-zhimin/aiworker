<template>
  <section class="panel">
    <div class="panel-head">
      <span>{{ t('runWorkbench.timeline.header', { count: attempts.length }) }}</span>
    </div>
    <div v-if="loading && !attempts.length" class="panel-hint">{{ t('runWorkbench.timeline.loading') }}</div>
    <div v-else-if="!attempts.length" class="panel-hint">{{ t('runWorkbench.timeline.empty') }}</div>
    <div v-else class="table-scroll">
      <table class="wb-table">
        <thead>
          <tr>
            <th>{{ t('runWorkbench.timeline.node') }}</th>
            <th class="col-num">{{ t('runWorkbench.timeline.attempt') }}</th>
            <th class="col-num">{{ t('runWorkbench.timeline.rework') }}</th>
            <th>{{ t('runWorkbench.timeline.state') }}</th>
            <th>{{ t('runWorkbench.timeline.started') }}</th>
            <th class="col-num">{{ t('runWorkbench.timeline.duration') }}</th>
            <th>{{ t('runWorkbench.timeline.error') }}</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="row in attempts" :key="row.id">
            <td class="cell-node">{{ row.nodeName || '-' }}</td>
            <td class="col-num">{{ row.attemptNo }}</td>
            <td class="col-num">{{ row.reworkNo }}</td>
            <td>
              <span class="state-badge" :class="'state-' + row.state">{{ row.state }}</span>
            </td>
            <td class="cell-time">{{ formatTime(row.createdAt) }}</td>
            <td class="col-num">{{ durationOf(row) }}</td>
            <td class="cell-err" :title="row.errorMessage || ''">{{ row.errorMessage || '-' }}</td>
          </tr>
        </tbody>
      </table>
    </div>
  </section>
</template>

<script setup lang="ts">
import { useI18n } from 'vue-i18n'
import type { RunAttempt } from '@/api'

defineProps<{
  attempts: RunAttempt[]
  loading: boolean
}>()

const { t } = useI18n()

function formatTime(iso?: string | null) {
  if (!iso) return '-'
  return iso.replace('T', ' ').slice(0, 19)
}

function durationOf(row: RunAttempt) {
  if (!row.createdAt || !row.completedAt) return '-'
  const start = new Date(row.createdAt).getTime()
  const end = new Date(row.completedAt).getTime()
  if (!Number.isFinite(start) || !Number.isFinite(end) || end < start) return '-'
  return `${Math.round((end - start) / 1000)}s`
}
</script>

<style scoped>
.panel {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  border: 1px solid var(--mc-border-light);
  border-radius: 10px;
  background: var(--mc-bg-elevated);
  overflow: hidden;
}
.panel-head {
  padding: 10px 14px;
  border-bottom: 1px solid var(--mc-border-light);
  font-size: 13px;
  font-weight: 600;
}
.panel-hint {
  padding: 24px;
  opacity: 0.7;
  font-size: 13px;
}
.table-scroll {
  flex: 1;
  overflow: auto;
}
.wb-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12.5px;
}
.wb-table th,
.wb-table td {
  padding: 8px 12px;
  text-align: left;
  border-bottom: 1px solid var(--mc-border-light);
  white-space: nowrap;
}
.wb-table th {
  position: sticky;
  top: 0;
  background: var(--mc-bg-elevated);
  font-size: 11px;
  text-transform: uppercase;
  letter-spacing: 0.04em;
  opacity: 0.7;
}
.col-num { text-align: right; }
.cell-node { font-weight: 500; }
.cell-time { font-family: 'JetBrains Mono', Consolas, monospace; font-size: 11px; }
.cell-err {
  max-width: 280px;
  overflow: hidden;
  text-overflow: ellipsis;
  color: var(--mc-danger);
}
.state-badge {
  text-transform: uppercase;
  font-size: 10px;
  letter-spacing: 0.04em;
  padding: 2px 6px;
  border-radius: 4px;
  background: var(--mc-bg-muted);
}
.state-badge.state-succeeded { background: var(--workflows-state-succeeded-bg); color: var(--workflows-state-succeeded-text); }
.state-badge.state-failed { background: var(--workflows-state-failed-bg); color: var(--workflows-state-failed-text); }
.state-badge.state-paused { background: var(--workflows-state-paused-bg); color: var(--workflows-state-paused-text); }
.state-badge.state-running { background: var(--workflows-state-running-bg); color: var(--workflows-state-running-text); }
.state-badge.state-skipped { background: var(--workflows-state-skipped-bg); color: var(--workflows-state-skipped-text); }
</style>
