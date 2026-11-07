<template>
  <div class="page-container">
    <div class="page-shell">
      <div class="page-header">
        <div class="page-lead">
          <div class="page-kicker">{{ t('taskBoard.kicker') }}</div>
          <h1 class="page-title">{{ t('taskBoard.title') }}</h1>
          <p class="page-desc">{{ t('taskBoard.desc') }}</p>
        </div>
        <div class="header-actions">
          <button class="action-btn" :disabled="loading" @click="fetchData">
            {{ t('taskBoard.refresh') }}
          </button>
          <button class="action-btn" :disabled="loading" @click="reconcile">
            {{ t('taskBoard.reconcile') }}
          </button>
        </div>
      </div>

      <div class="page-body">
        <div class="board-filters">
          <el-select
            v-model="sources"
            multiple
            collapse-tags
            clearable
            :placeholder="t('taskBoard.filterSource')"
            style="min-width: 240px"
          >
            <el-option
              v-for="s in sourceOptions"
              :key="s"
              :label="t(`taskBoard.source.${s}`)"
              :value="s"
            />
          </el-select>

          <el-select
            v-model="statuses"
            multiple
            collapse-tags
            clearable
            :placeholder="t('taskBoard.filterStatus')"
            style="min-width: 260px"
          >
            <el-option
              v-for="s in statusOptions"
              :key="s"
              :label="t(`taskBoard.status.${s}`)"
              :value="s"
            />
          </el-select>

          <el-input
            v-model="agentId"
            clearable
            :placeholder="t('taskBoard.filterAgent')"
            style="max-width: 200px"
          />
        </div>

        <div v-if="stats" class="summary-cards">
          <div class="summary-card">
            <div class="card-kicker">{{ t('taskBoard.stats.total') }}</div>
            <div class="card-value">{{ stats.total }}</div>
          </div>
          <div class="summary-card">
            <div class="card-kicker">{{ t('taskBoard.stats.actionable') }}</div>
            <div class="card-value">{{ stats.actionable }}</div>
          </div>
          <div class="summary-card">
            <div class="card-kicker">{{ t('taskBoard.stats.withFailures') }}</div>
            <div class="card-value">{{ stats.withFailures }}</div>
          </div>
        </div>

        <div v-if="loading && !rows.length" class="loading-state">
          <div class="spinner"></div>
          <p>{{ t('taskBoard.loading') }}</p>
        </div>

        <div v-else-if="error" class="empty-state">
          <span class="empty-icon">⚠️</span>
          <p>{{ error }}</p>
          <button class="action-btn" @click="fetchData">{{ t('taskBoard.refresh') }}</button>
        </div>

        <el-table v-else :data="rows" stripe size="default" empty-text="">
          <el-table-column :label="t('taskBoard.column.title')" min-width="260">
            <template #default="{ row }">
              <span class="board-title">{{ row.title || row.sourceId }}</span>
            </template>
          </el-table-column>

          <el-table-column :label="t('taskBoard.column.source')" width="120">
            <template #default="{ row }">
              {{ t(`taskBoard.source.${row.sourceType}`) }}
            </template>
          </el-table-column>

          <el-table-column :label="t('taskBoard.column.status')" width="170">
            <template #default="{ row }">
              <span class="status-tag" :class="statusClass(row.status)">
                {{ t(`taskBoard.status.${row.status}`) }}
                <span v-if="row.failureCount" class="fail-badge">+{{ row.failureCount }}</span>
              </span>
              <div v-if="row.waitingReason" class="waiting-hint">
                {{ t(`taskBoard.waiting.${row.waitingReason}`) }}
              </div>
            </template>
          </el-table-column>

          <el-table-column :label="t('taskBoard.column.agent')" width="140">
            <template #default="{ row }">{{ row.agentId || '—' }}</template>
          </el-table-column>

          <el-table-column :label="t('taskBoard.column.channel')" width="110">
            <template #default="{ row }">{{ row.channel || '—' }}</template>
          </el-table-column>

          <el-table-column :label="t('taskBoard.column.started')" width="180">
            <template #default="{ row }">{{ formatTime(row.startedAt) }}</template>
          </el-table-column>

          <template #empty>
            <div class="empty-state">
              <p>{{ t('taskBoard.empty') }}</p>
            </div>
          </template>
        </el-table>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { taskBoardApi } from '@/api/index'
import type {
  TaskBoardItem,
  TaskBoardSourceType,
  TaskBoardStats,
  TaskBoardStatusValue,
} from '@/api/index'
import { mcToast } from '@/composables/useMcToast'

const { t } = useI18n()

const loading = ref(false)
const error = ref<string | null>(null)
const rows = ref<TaskBoardItem[]>([])
const stats = ref<TaskBoardStats | null>(null)

const sources = ref<TaskBoardSourceType[]>([])
const statuses = ref<TaskBoardStatusValue[]>([])
const agentId = ref('')

const sourceOptions: TaskBoardSourceType[] = [
  'team_task',
  'conversation',
  'workflow_run',
  'trigger_run',
]
const statusOptions: TaskBoardStatusValue[] = [
  'queued',
  'running',
  'waiting_human',
  'completed',
  'completed_with_failures',
  'failed',
  'cancelled',
]

function buildParams() {
  return {
    sources: sources.value.length ? sources.value.join(',') : undefined,
    statuses: statuses.value.length ? statuses.value.join(',') : undefined,
    agentId: agentId.value.trim() || undefined,
    limit: 200,
  }
}

async function fetchData() {
  loading.value = true
  error.value = null
  try {
    const p = buildParams()
    // http's response interceptor returns the R<T> envelope, so the payload
    // lives one level down. Callers read `.data` — same convention as the
    // other admin pages (see TokenUsage.vue).
    const listRes: any = await taskBoardApi.list(p)
    const statsRes: any = await taskBoardApi.stats(p)
    rows.value = listRes?.data ?? []
    stats.value = statsRes?.data ?? null
  } catch (e: any) {
    error.value = e?.message || String(e)
  } finally {
    loading.value = false
  }
}

async function reconcile() {
  try {
    const res: any = await taskBoardApi.reconcile()
    mcToast.success(t('taskBoard.reconciled', { n: res?.data?.projected ?? 0 }))
    await fetchData()
  } catch (e: any) {
    mcToast.error(e?.message || String(e))
  }
}

function statusClass(status: string): string {
  switch (status) {
    case 'running':
      return 'is-running'
    case 'waiting_human':
      return 'is-waiting'
    case 'completed':
      return 'is-done'
    case 'completed_with_failures':
      return 'is-partial'
    case 'failed':
      return 'is-failed'
    case 'cancelled':
      return 'is-cancelled'
    default:
      return 'is-queued'
  }
}

function formatTime(value?: string | null): string {
  if (!value) return '—'
  return value.replace('T', ' ').slice(0, 19)
}

onMounted(fetchData)
</script>

<style scoped>
.board-filters {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  margin-bottom: 16px;
}

.board-title {
  font-weight: 600;
}

.status-tag {
  display: inline-block;
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 12px;
  line-height: 18px;
  border: 1px solid transparent;
}

.status-tag.is-queued {
  background: rgba(148, 163, 184, 0.14);
  color: #64748b;
}
.status-tag.is-running {
  background: rgba(59, 130, 246, 0.14);
  color: #2563eb;
}
.status-tag.is-waiting {
  background: rgba(245, 158, 11, 0.16);
  color: #b45309;
}
.status-tag.is-done {
  background: rgba(16, 185, 129, 0.14);
  color: #059669;
}
.status-tag.is-partial {
  background: rgba(217, 119, 6, 0.14);
  color: #c2410c;
}
.status-tag.is-failed {
  background: rgba(239, 68, 68, 0.14);
  color: #dc2626;
}
.status-tag.is-cancelled {
  background: rgba(100, 116, 139, 0.12);
  color: #94a3b8;
}

.fail-badge {
  margin-left: 4px;
  font-weight: 700;
}

.waiting-hint {
  margin-top: 2px;
  font-size: 11px;
  color: #b45309;
}

.summary-cards {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(140px, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}

.summary-card {
  border: 1px solid var(--el-border-color-lighter, #ebeef5);
  border-radius: 10px;
  padding: 12px 14px;
}

.card-kicker {
  font-size: 12px;
  opacity: 0.7;
}

.card-value {
  font-size: 22px;
  font-weight: 700;
}
</style>
