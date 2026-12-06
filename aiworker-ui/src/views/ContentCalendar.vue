<template>
  <div class="mc-page-shell">
    <div class="mc-page-frame">
      <div class="mc-page-inner content-calendar">
        <McPageHeader
          :title="t('contentCalendar.title')"
          :description="t('contentCalendar.subtitle')"
        />

    <!-- Status summary cards -->
    <div class="summary-cards">
      <button
        v-for="card in summaryCards"
        :key="card.key"
        class="summary-card mc-surface-card"
        :class="[{ active: statusFilter === card.key }, `accent-${card.tone}`]"
        :aria-pressed="statusFilter === card.key"
        @click="toggleStatus(card.key)"
      >
        <span class="card-dot" :class="`dot-${card.tone}`"></span>
        <div class="card-count">{{ card.count }}</div>
        <div class="card-label">{{ card.label }}</div>
      </button>
    </div>

    <!-- Filter bar -->
    <div class="filters mc-surface-card">
      <el-select v-model="platformFilter" :placeholder="t('contentCalendar.allPlatforms')" clearable @change="reload" class="platform-select">
        <el-option :label="t('contentCalendar.platformGzh')" value="gzh" />
        <el-option :label="t('contentCalendar.platformXhs')" value="xhs" />
      </el-select>
      <button class="mc-btn mc-btn--secondary refresh-btn" @click="reload">
        <svg width="15" height="15" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><polyline points="23 4 23 10 17 10"/><path d="M20.49 15a9 9 0 1 1-2.12-9.36L23 10"/></svg>
        {{ t('contentCalendar.refresh') }}
      </button>
    </div>

    <!-- Table -->
    <div class="table-card mc-surface-card">
      <el-table :data="rows" v-loading="loading" class="calendar-table" :show-header="true">
        <el-table-column :label="t('contentCalendar.platform')" width="110">
          <template #default="{ row }">
            <span class="platform-pill" :class="row.platform === 'gzh' ? 'pill-gzh' : 'pill-xhs'">
              {{ row.platform === 'gzh' ? t('contentCalendar.platformGzh') : t('contentCalendar.platformXhs') }}
            </span>
          </template>
        </el-table-column>
        <el-table-column :label="t('contentCalendar.colTitle')" min-width="240">
          <template #default="{ row }">
            <a v-if="row.previewUrl" :href="row.previewUrl" target="_blank" rel="noopener" class="title-link">
              {{ row.title || t('contentCalendar.untitled') }}
              <svg width="12" height="12" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" class="ext-icon"><path d="M18 13v6a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2h6"/><polyline points="15 3 21 3 21 9"/><line x1="10" y1="14" x2="21" y2="3"/></svg>
            </a>
            <span v-else>{{ row.title || t('contentCalendar.untitled') }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="topic" :label="t('contentCalendar.topic')" min-width="150" show-overflow-tooltip>
          <template #default="{ row }"><span class="topic-text">{{ row.topic || '—' }}</span></template>
        </el-table-column>
        <el-table-column :label="t('contentCalendar.status')" width="120">
          <template #default="{ row }">
            <span class="status-chip" :class="`chip-${row.status || 'unknown'}`">{{ statusLabel(row.status) }}</span>
          </template>
        </el-table-column>
        <el-table-column :label="t('contentCalendar.createTime')" width="160">
          <template #default="{ row }"><span class="time-text">{{ formatTime(row.createTime) }}</span></template>
        </el-table-column>
        <el-table-column :label="t('contentCalendar.publishTime')" width="160">
          <template #default="{ row }"><span class="time-text">{{ formatTime(row.publishTime) || '—' }}</span></template>
        </el-table-column>
      </el-table>

      <div class="pager">
        <el-pagination
          layout="prev, pager, next, total"
          :total="total"
          :page-size="pageSize"
          :current-page="page"
          @current-change="onPageChange"
        />
      </div>
    </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, computed, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { contentItemApi } from '@/api'
import McPageHeader from '@/components/common/McPageHeader.vue'

const { t } = useI18n()

interface ContentItem {
  id: string | number
  platform: string
  topic?: string
  title?: string
  status?: string
  previewUrl?: string
  createTime?: string
  publishTime?: string
}

const rows = ref<ContentItem[]>([])
const total = ref(0)
const page = ref(1)
const pageSize = ref(20)
const loading = ref(false)
const platformFilter = ref('')
const statusFilter = ref('')
const summary = ref<Record<string, number>>({})

const summaryCards = computed(() => [
  { key: '', label: t('contentCalendar.total'), count: summary.value.total ?? 0, tone: 'primary' },
  { key: 'packaged', label: t('contentCalendar.packaged'), count: summary.value.packaged ?? 0, tone: 'amber' },
  { key: 'draft', label: t('contentCalendar.draft'), count: summary.value.draft ?? 0, tone: 'gray' },
  { key: 'published', label: t('contentCalendar.published'), count: summary.value.published ?? 0, tone: 'green' },
])

function statusLabel(s?: string) {
  return t(`contentCalendar.st_${s || 'unknown'}`)
}
function formatTime(v?: string) {
  if (!v) return ''
  return v.replace('T', ' ').slice(0, 16)
}

async function loadSummary() {
  try {
    const res: any = await contentItemApi.summary()
    summary.value = res.data || res || {}
  } catch {
    summary.value = {}
  }
}

async function reload() {
  loading.value = true
  try {
    const res: any = await contentItemApi.list({
      page: page.value,
      size: pageSize.value,
      platform: platformFilter.value || undefined,
      status: statusFilter.value || undefined,
    })
    const data = res.data || res
    rows.value = data.records || data.list || []
    total.value = Number(data.total ?? rows.value.length)
  } catch {
    rows.value = []
    total.value = 0
  } finally {
    loading.value = false
  }
}

function toggleStatus(key: string) {
  statusFilter.value = statusFilter.value === key ? '' : key
  page.value = 1
  reload()
}
function onPageChange(p: number) {
  page.value = p
  reload()
}

onMounted(() => {
  loadSummary()
  reload()
})
</script>

<style scoped>
.content-calendar { max-width: var(--mc-form-content-width); margin: 0 auto; }

/* Summary cards — clickable filters, so hover stays light (border + tint) */
.summary-cards { display: flex; gap: 12px; margin-bottom: 16px; flex-wrap: wrap; }
.summary-card {
  position: relative; flex: 1; min-width: 130px; padding: 14px 16px;
  cursor: pointer; text-align: left; font-family: inherit;
  transition: border-color 0.16s ease, background 0.16s ease;
  overflow: hidden;
}
.summary-card:hover { border-color: var(--mc-border-strong); background: var(--mc-bg-muted); box-shadow: none; }
.summary-card:focus-visible { outline: 2px solid var(--mc-primary); outline-offset: 2px; }
.summary-card.active,
.summary-card.active:hover { border-color: var(--mc-primary); background: var(--mc-primary-bg); box-shadow: none; }
.card-dot { position: absolute; top: 14px; right: 16px; width: 8px; height: 8px; border-radius: var(--mc-radius-full); }
.dot-primary { background: var(--mc-primary); }
.dot-amber { background: var(--mc-warning); }
.dot-gray { background: var(--mc-text-tertiary); }
.dot-green { background: var(--mc-success); }
.card-count { font-size: var(--mc-text-xl); font-weight: 600; line-height: var(--mc-leading-tight); color: var(--mc-text-primary); }
.card-label { font-size: var(--mc-text-sm); color: var(--mc-text-secondary); margin-top: 2px; }

/* Filter bar — static surface, no hover elevation */
.filters { display: flex; gap: 8px; align-items: center; flex-wrap: wrap; padding: 10px 12px; margin-bottom: 16px; }
.filters:hover { box-shadow: var(--mc-shadow-soft); }
.platform-select { width: 170px; }
.refresh-btn { gap: 6px; }

/* Table card */
.table-card { padding: 8px 8px 14px; overflow-x: auto; }
.table-card:hover { box-shadow: var(--mc-shadow-soft); }
.calendar-table { width: 100%; background: transparent; }
.calendar-table :deep(.el-table__inner-wrapper::before) { display: none; }
.calendar-table :deep(.el-table),
.calendar-table :deep(.el-table__body-wrapper),
.calendar-table :deep(.el-table tr),
.calendar-table :deep(.el-table th.el-table__cell),
.calendar-table :deep(.el-table td.el-table__cell) { background: transparent; }
.calendar-table :deep(.el-table th.el-table__cell) {
  font-weight: 600; color: var(--mc-text-tertiary); font-size: var(--mc-text-sm); border-bottom: 1px solid var(--mc-border-light);
}
.calendar-table :deep(.el-table td.el-table__cell) { border-bottom: 1px solid var(--mc-border-light); }
.calendar-table :deep(.el-table__row:hover > td.el-table__cell) { background: var(--mc-bg-muted); }

/* Platform pills */
.platform-pill { display: inline-block; padding: 3px 10px; border-radius: var(--mc-radius-full); font-size: var(--mc-text-sm); font-weight: 600; white-space: nowrap; }
.pill-gzh { background: var(--mc-primary-bg); color: var(--mc-primary); }
.pill-xhs { background: var(--mc-success-bg); color: var(--mc-success); }

/* Status chips */
.status-chip { display: inline-block; padding: 3px 10px; border-radius: var(--mc-radius-full); font-size: var(--mc-text-sm); font-weight: 500; }
.chip-packaged { color: var(--mc-warning); background: var(--mc-warning-bg); }
.chip-published { color: var(--mc-success); background: var(--mc-success-bg); }
.chip-draft { color: var(--mc-text-tertiary); background: var(--mc-bg-muted); }
.chip-failed { color: var(--mc-danger); background: var(--mc-danger-bg); }
.chip-unknown { color: var(--mc-text-tertiary); background: var(--mc-bg-muted); }

.title-link { display: inline-flex; align-items: center; gap: 5px; color: var(--mc-text-primary); text-decoration: none; font-weight: 500; }
.title-link:hover { color: var(--mc-primary); }
.title-link:focus-visible { outline: 2px solid var(--mc-primary); outline-offset: 2px; }
.title-link .ext-icon { opacity: 0; transition: opacity 0.15s; }
.title-link:hover .ext-icon { opacity: 0.7; }
.topic-text { color: var(--mc-text-secondary); font-size: var(--mc-text-sm); }
.time-text { color: var(--mc-text-tertiary); font-size: var(--mc-text-sm); }

.pager { margin-top: 14px; display: flex; justify-content: flex-end; padding: 0 8px; }

/* Narrow screens — cards stack 2-up, toolbar goes full width, table scrolls */
@media (max-width: 600px) {
  .summary-cards { gap: 8px; }
  .summary-card { flex: 1 1 calc(50% - 4px); min-width: 0; }
  .filters { flex-direction: column; align-items: stretch; }
  .platform-select { width: 100%; }
  .refresh-btn { justify-content: center; }
  .pager { justify-content: center; }
}
</style>
