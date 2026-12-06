<template>
  <div class="settings-section">
    <div class="mc-page-header">
      <div class="mc-page-header__main">
        <div class="mc-page-kicker">{{ t('tokenUsage.kicker') }}</div>
        <h1 class="mc-page-title">{{ t('tokenUsage.title') }}</h1>
        <p class="mc-page-desc">{{ t('tokenUsage.desc') }}</p>
      </div>
      <div class="mc-page-header__actions">
        <div class="date-range">
          <el-date-picker
            v-model="dateRange"
            type="daterange"
            range-separator="–"
            :start-placeholder="t('tokenUsage.startDate')"
            :end-placeholder="t('tokenUsage.endDate')"
            format="YYYY-MM-DD"
            value-format="YYYY-MM-DD"
            :clearable="false"
            size="default"
          />
        </div>
        <button class="mc-btn mc-btn--secondary" :disabled="loading" @click="fetchData">
          <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
            <polyline points="23 4 23 10 17 10"/>
            <path d="M20.49 15a9 9 0 1 1-2.12-9.36L23 10"/>
          </svg>
          {{ t('tokenUsage.refresh') }}
        </button>
      </div>
    </div>

    <div class="page-body">
      <McStateView v-if="loading && !data" state="loading" :title="t('common.loading')" />

      <McStateView
        v-else-if="error"
        state="error"
        :title="error"
        :retry-text="t('tokenUsage.refresh')"
        @retry="fetchData"
      />

      <template v-else-if="data">
        <div v-if="data.totalMessages > 0" class="summary-cards">
          <div class="summary-card mc-surface-card">
            <div class="card-kicker">{{ t('tokenUsage.promptTokens') }}</div>
            <div class="card-value">{{ formatNumber(data.totalPromptTokens) }}</div>
          </div>
          <div class="summary-card mc-surface-card">
            <div class="card-kicker">{{ t('tokenUsage.completionTokens') }}</div>
            <div class="card-value">{{ formatNumber(data.totalCompletionTokens) }}</div>
          </div>
          <div class="summary-card mc-surface-card">
            <div class="card-kicker">{{ t('tokenUsage.assistantMessages') }}</div>
            <div class="card-value">{{ formatNumber(data.totalMessages) }}</div>
          </div>
          <div v-if="(data.totalCacheReadTokens || 0) + (data.totalCacheWriteTokens || 0) > 0" class="summary-card mc-surface-card">
            <div class="card-kicker">{{ t('tokenUsage.cacheReadTokens') }}</div>
            <div class="card-value">{{ formatNumber(data.totalCacheReadTokens) }}</div>
          </div>
          <div v-if="(data.totalCacheReadTokens || 0) + (data.totalCacheWriteTokens || 0) > 0" class="summary-card mc-surface-card">
            <div class="card-kicker">{{ t('tokenUsage.cacheWriteTokens') }}</div>
            <div class="card-value">{{ formatNumber(data.totalCacheWriteTokens) }}</div>
          </div>
          <div v-if="(data.totalReasoningTokens || 0) > 0" class="summary-card mc-surface-card">
            <div class="card-kicker">{{ t('tokenUsage.reasoningTokens') }}</div>
            <div class="card-value">{{ formatNumber(data.totalReasoningTokens) }}</div>
          </div>
        </div>

        <McStateView
          v-if="data.totalMessages === 0"
          state="empty"
          :title="t('tokenUsage.noData')"
        />

        <div v-if="data.byModel && data.byModel.length > 0" class="table-section">
          <h2 class="section-title">{{ t('tokenUsage.byModel') }}</h2>
          <div class="mc-table-container">
            <table class="data-table">
              <thead>
                <tr>
                  <th>{{ t('tokenUsage.provider') }}</th>
                  <th>{{ t('tokenUsage.model') }}</th>
                  <th class="num-col">{{ t('tokenUsage.promptTokens') }}</th>
                  <th class="num-col">{{ t('tokenUsage.completionTokens') }}</th>
                  <th class="num-col">{{ t('tokenUsage.messageCount') }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="(item, idx) in data.byModel" :key="idx">
                  <td><span class="mono-text mono-text--truncate" :title="item.runtimeProvider || '-'">{{ item.runtimeProvider || '-' }}</span></td>
                  <td><span class="mono-text mono-text--truncate mono-text--wide" :title="item.runtimeModel || '-'">{{ item.runtimeModel || '-' }}</span></td>
                  <td class="num-col">{{ formatNumber(item.promptTokens) }}</td>
                  <td class="num-col">{{ formatNumber(item.completionTokens) }}</td>
                  <td class="num-col">{{ formatNumber(item.messageCount) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>

        <div v-if="data.byDate && data.byDate.length > 0" class="table-section">
          <h2 class="section-title">{{ t('tokenUsage.byDate') }}</h2>
          <div class="mc-table-container">
            <table class="data-table">
              <thead>
                <tr>
                  <th>{{ t('tokenUsage.date') }}</th>
                  <th class="num-col">{{ t('tokenUsage.promptTokens') }}</th>
                  <th class="num-col">{{ t('tokenUsage.completionTokens') }}</th>
                  <th class="num-col">{{ t('tokenUsage.messageCount') }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="item in data.byDate" :key="item.date">
                  <td>{{ item.date }}</td>
                  <td class="num-col">{{ formatNumber(item.promptTokens) }}</td>
                  <td class="num-col">{{ formatNumber(item.completionTokens) }}</td>
                  <td class="num-col">{{ formatNumber(item.messageCount) }}</td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>
      </template>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { mcToast } from '@/composables/useMcToast'
import { tokenUsageApi } from '@/api/index'
import McStateView from '@/components/common/McStateView.vue'
import type { TokenUsageSummary } from '@/types/tokenUsage'

const { t } = useI18n()
const loading = ref(false)
const error = ref<string | null>(null)
const data = ref<TokenUsageSummary | null>(null)

const today = new Date()
const thirtyDaysAgo = new Date(today)
thirtyDaysAgo.setDate(thirtyDaysAgo.getDate() - 30)

function toDateStr(d: Date): string {
  return d.toISOString().slice(0, 10)
}

const dateRange = ref<[string, string]>([toDateStr(thirtyDaysAgo), toDateStr(today)])

function formatNumber(n: number): string {
  if (n == null) return '0'
  return n.toLocaleString()
}

async function fetchData() {
  loading.value = true
  error.value = null
  try {
    const res: any = await tokenUsageApi.getSummary({
      startDate: dateRange.value[0],
      endDate: dateRange.value[1],
    })
    data.value = res.data || null
  } catch (e: any) {
    const msg = t('tokenUsage.loadFailed')
    mcToast.error(msg)
    error.value = msg
    data.value = null
  } finally {
    loading.value = false
  }
}

onMounted(fetchData)
</script>

<style scoped>
.settings-section {
  display: flex;
  flex-direction: column;
  gap: 0;
  width: 100%;
}

.mc-page-header { margin-bottom: 16px; }

.page-body {
  display: flex;
  flex-direction: column;
  gap: 18px;
}

.summary-cards {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 16px;
}

.summary-card {
  padding: 18px 20px;
}

.card-kicker {
  margin-bottom: 10px;
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.08em;
  text-transform: uppercase;
  color: var(--mc-text-tertiary);
}

.card-value {
  font-size: clamp(24px, 3vw, 32px);
  line-height: 1.1;
  font-weight: 700;
  color: var(--mc-text-primary);
  font-variant-numeric: tabular-nums;
}

.section-title {
  font-size: 15px;
  font-weight: 600;
  color: var(--mc-text-primary);
  margin: 0 0 10px;
}

.table-section {
  display: flex;
  flex-direction: column;
  min-width: 0;
}

.data-table {
  width: 100%;
  min-width: 620px;
  border-collapse: collapse;
  table-layout: fixed;
}

.data-table th {
  padding: 10px 16px;
  text-align: left;
  font-size: 11px;
  font-weight: 700;
  color: var(--mc-text-secondary);
  text-transform: uppercase;
  letter-spacing: 0.08em;
  background: var(--mc-bg-muted);
  border-bottom: 1px solid var(--mc-border);
}

.data-table td {
  padding: 12px 16px;
  font-size: 13px;
  color: var(--mc-text-primary);
  border-bottom: 1px solid var(--mc-border-light);
}

.data-table tr:last-child td {
  border-bottom: none;
}

.data-table tbody tr:hover td {
  background: var(--mc-bg-muted);
}

.num-col {
  text-align: right;
  font-variant-numeric: tabular-nums;
}

.mono-text {
  font-family: var(--mc-font-mono);
  font-size: 13px;
}

.mono-text--truncate {
  display: inline-block;
  max-width: 140px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  vertical-align: bottom;
}

.mono-text--wide {
  max-width: 220px;
}

.date-range :deep(.el-date-editor) {
  --el-date-editor-width: 260px;
}

@media (max-width: 768px) {
  .summary-cards {
    grid-template-columns: 1fr;
  }
  .mc-page-header__actions {
    width: 100%;
  }
  .date-range {
    width: 100%;
  }
  .date-range :deep(.el-date-editor) {
    width: 100%;
  }
  .mc-page-header__actions .mc-btn {
    width: 100%;
    justify-content: center;
  }
}
</style>