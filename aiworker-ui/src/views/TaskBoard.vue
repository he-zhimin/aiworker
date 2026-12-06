<template>
  <div class="mc-page-shell">
    <div class="mc-page-frame">
      <div class="mc-page-inner taskboard-page">
        <McPageHeader
          :kicker="t('taskBoard.kicker')"
          :title="t('taskBoard.title')"
          :description="t('taskBoard.desc')"
        >
          <template #actions>
            <button class="mc-btn mc-btn--secondary" :disabled="loading" @click="fetchData">
              {{ t('taskBoard.refresh') }}
            </button>
            <button class="mc-btn mc-btn--secondary" :disabled="loading" @click="reconcile">
              {{ t('taskBoard.reconcile') }}
            </button>
          </template>
        </McPageHeader>

        <div class="page-body">
          <div class="board-filters mc-table-toolbar">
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
            <div class="summary-card mc-surface-card">
              <div class="card-kicker">{{ t('taskBoard.stats.total') }}</div>
              <div class="card-value">{{ stats.total }}</div>
            </div>
            <div class="summary-card mc-surface-card">
              <div class="card-kicker">{{ t('taskBoard.stats.actionable') }}</div>
              <div class="card-value">{{ stats.actionable }}</div>
            </div>
            <div class="summary-card mc-surface-card">
              <div class="card-kicker">{{ t('taskBoard.stats.withFailures') }}</div>
              <div class="card-value">{{ stats.withFailures }}</div>
            </div>
          </div>

          <McStateView
            v-if="loading && !rows.length"
            state="loading"
            :title="t('taskBoard.loading')"
          />

          <McStateView
            v-else-if="error"
            state="error"
            :description="error"
            :retry-text="t('taskBoard.refresh')"
            @retry="fetchData"
          />

          <div v-else class="mc-table-container">
            <el-table :data="rows" stripe size="default" empty-text="">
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
import McPageHeader from '@/components/common/McPageHeader.vue'
import McStateView from '@/components/common/McStateView.vue'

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
  background: var(--task-board-status-tag-is-queued-bg);
  color: var(--task-board-status-tag-is-queued-text);
}
.status-tag.is-running {
  background: var(--task-board-status-tag-is-running-bg);
  color: var(--task-board-status-tag-is-running-text);
}
.status-tag.is-waiting {
  background: var(--task-board-status-tag-is-waiting-bg);
  color: var(--task-board-status-tag-is-waiting-text);
}
.status-tag.is-done {
  background: var(--task-board-status-tag-is-done-bg);
  color: var(--task-board-status-tag-is-done-text);
}
.status-tag.is-partial {
  background: var(--task-board-status-tag-is-partial-bg);
  color: var(--task-board-status-tag-is-partial-text);
}
.status-tag.is-failed {
  background: var(--task-board-status-tag-is-failed-bg);
  color: var(--task-board-status-tag-is-failed-text);
}
.status-tag.is-cancelled {
  background: var(--task-board-status-tag-is-cancelled-bg);
  color: var(--task-board-status-tag-is-cancelled-text);
}

.fail-badge {
  margin-left: 4px;
  font-weight: 700;
}

.waiting-hint {
  margin-top: 2px;
  font-size: 11px;
  color: var(--task-board-waiting-hint-text);
}

.summary-cards {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(140px, 1fr));
  gap: 12px;
  margin-bottom: 16px;
}

.summary-card {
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
