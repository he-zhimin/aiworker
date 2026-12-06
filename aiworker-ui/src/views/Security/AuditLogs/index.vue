<template>
  <div class="settings-section">
    <div class="mc-page-header">
      <div class="mc-page-header__main">
        <h2 class="mc-page-title">{{ t('security.audit.title') }}</h2>
        <p class="mc-page-desc">{{ t('security.audit.desc') }}</p>
      </div>
    </div>

    <!-- Audit Config -->
    <div class="config-panel mc-surface-card">
      <h3 class="config-title">{{ t('security.audit.config.title') }}</h3>
      <div class="config-grid">
        <div class="config-item">
          <div class="config-label-row">
            <label>{{ t('security.audit.config.enabled') }}</label>
            <label class="toggle-switch">
              <input type="checkbox" v-model="auditConfig.auditEnabled" @change="saveAuditConfig" />
              <span class="toggle-slider"></span>
            </label>
          </div>
          <p class="config-hint">{{ t('security.audit.config.enabledHint') }}</p>
        </div>
        <div class="config-item">
          <label>{{ t('security.audit.config.minSeverity') }}</label>
          <select v-model="auditConfig.auditMinSeverity" @change="saveAuditConfig" class="filter-select">
            <option value="INFO">{{ t('security.severity.INFO') }}</option>
            <option value="LOW">{{ t('security.severity.LOW') }}</option>
            <option value="MEDIUM">{{ t('security.severity.MEDIUM') }}</option>
            <option value="HIGH">{{ t('security.severity.HIGH') }}</option>
            <option value="CRITICAL">{{ t('security.severity.CRITICAL') }}</option>
          </select>
          <p class="config-hint">{{ t('security.audit.config.minSeverityHint') }}</p>
        </div>
        <div class="config-item">
          <label>{{ t('security.audit.config.retentionDays') }}</label>
          <input
            type="number"
            v-model.number="auditConfig.auditRetentionDays"
            @change="saveAuditConfig"
            class="filter-input retention-input"
            min="0"
            max="3650"
          />
          <p class="config-hint">{{ t('security.audit.config.retentionDaysHint') }}</p>
        </div>
      </div>
    </div>

    <!-- Stats Cards -->
    <div class="stats-grid">
      <div class="audit-stat mc-surface-card">
        <div class="stat-value">{{ auditStats.total || 0 }}</div>
        <div class="stat-label">{{ t('security.audit.stats.total') }}</div>
      </div>
      <div class="audit-stat stat-blocked mc-surface-card">
        <div class="stat-value">{{ auditStats.blocked || 0 }}</div>
        <div class="stat-label">{{ t('security.audit.stats.blocked') }}</div>
      </div>
      <div class="audit-stat stat-approval mc-surface-card">
        <div class="stat-value">{{ auditStats.needsApproval || 0 }}</div>
        <div class="stat-label">{{ t('security.audit.stats.needsApproval') }}</div>
      </div>
      <div class="audit-stat stat-allowed mc-surface-card">
        <div class="stat-value">{{ auditStats.allowed || 0 }}</div>
        <div class="stat-label">{{ t('security.audit.stats.allowed') }}</div>
      </div>
    </div>

    <!-- Filters -->
    <div class="mc-table-toolbar">
      <input
        v-model="auditFilters.toolName"
        :placeholder="t('security.audit.filters.toolName')"
        class="filter-input"
      />
      <select v-model="auditFilters.decision" class="filter-select">
        <option value="">{{ t('security.audit.filters.decision') }}</option>
        <option value="ALLOW">{{ t('security.decision.ALLOW') }}</option>
        <option value="NEEDS_APPROVAL">{{ t('security.decision.NEEDS_APPROVAL') }}</option>
        <option value="BLOCK">{{ t('security.decision.BLOCK') }}</option>
      </select>
      <button
        class="mc-btn mc-btn--secondary icon-btn"
        :aria-label="t('common.refresh')"
        :title="t('common.refresh')"
        @click="loadAuditLogs"
      >
        <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
          <polyline points="1 4 1 10 7 10"/>
          <path d="M3.51 15a9 9 0 1 0 2.13-9.36L1 10"/>
        </svg>
      </button>
    </div>

    <!-- Audit Table -->
    <div class="rules-table-wrapper">
      <table class="rules-table">
        <thead>
          <tr>
            <th>{{ t('security.audit.columns.time') }}</th>
            <th>{{ t('security.audit.columns.tool') }}</th>
            <th>{{ t('security.audit.columns.decision') }}</th>
            <th>{{ t('security.audit.columns.severity') }}</th>
            <th>{{ t('security.audit.columns.conversationId') }}</th>
            <th></th>
          </tr>
        </thead>
        <tbody>
          <template v-for="log in auditLogs" :key="log.id">
            <tr>
              <td class="cell-time">{{ formatTime(log.createTime) }}</td>
              <td><code class="tool-name-code">{{ log.toolName }}</code></td>
              <td>
                <span class="decision-badge" :class="'decision-' + log.decision?.toLowerCase()">
                  {{ t('security.decision.' + log.decision) || log.decision }}
                </span>
                <!-- Auto-approve resolution outcome: why this NEEDS_APPROVAL call
                     was (not) auto-approved. NULL on rows predating the column
                     or on decisions that never reach the auto-grant layer. -->
                <div
                  v-if="log.autoApproveOutcome"
                  class="outcome-chip"
                  :class="outcomeClass(log.autoApproveOutcome)"
                  :title="log.autoApproveOutcome"
                >
                  {{ outcomeText(log.autoApproveOutcome) }}
                </div>
              </td>
              <td>
                <span v-if="log.maxSeverity" class="severity-badge" :class="'severity-' + log.maxSeverity?.toLowerCase()">
                  {{ t('security.severity.' + log.maxSeverity) || log.maxSeverity }}
                </span>
              </td>
              <td class="cell-conv">{{ truncateConvId(log.conversationId ?? null) }}</td>
              <td>
                <div class="action-btns">
                  <button
                    v-if="canViewMessage(log)"
                    type="button"
                    class="mc-btn mc-btn--secondary"
                    data-testid="view-triggering-message"
                    @click="viewTriggeringMessage(log)"
                  >
                    {{ t('security.audit.viewTriggeringMessage') }}
                  </button>
                  <button
                    v-if="log.findingsJson || log.autoApproveOutcome || hasProvenance(log) || !log.userMessageId"
                    type="button"
                    class="action-btn"
                    @click="toggleExpand(log.id)"
                    :title="t('security.audit.expandFindings')"
                  >
                    <svg
                      width="14" height="14" viewBox="0 0 24 24" fill="none"
                      stroke="currentColor" stroke-width="2"
                      :style="{ transform: expandedRows.has(log.id) ? 'rotate(180deg)' : '' }"
                    >
                      <polyline points="6 9 12 15 18 9"/>
                    </svg>
                  </button>
                </div>
              </td>
            </tr>
            <tr v-if="expandedRows.has(log.id)" class="expanded-row">
              <td colspan="6">
                <div class="findings-detail">
                  <div v-if="hasProvenance(log)" class="provenance-detail">
                    <div v-for="field in provenanceFields(log)" :key="field.key" class="provenance-item">
                      <span class="provenance-label">{{ t(`security.audit.provenance.${field.key}`) }}</span>
                      <code>{{ field.value }}</code>
                    </div>
                  </div>
                  <div v-if="!log.userMessageId" class="historical-note">
                    {{ t('security.audit.historicalRecord') }}
                  </div>
                  <div v-for="(finding, idx) in parseFindings(log.findingsJson ?? null)" :key="idx" class="finding-item">
                    <span class="severity-badge severity-sm" :class="'severity-' + finding.severity?.toLowerCase()">
                      {{ finding.severity }}
                    </span>
                    <span class="finding-category">{{ finding.category }}</span>
                    <span class="finding-title">{{ finding.title }}</span>
                    <span v-if="finding.remediation" class="finding-remediation">{{ finding.remediation }}</span>
                  </div>
                  <!-- Fixable misses (no grant, or a grant with a too-low ceiling)
                       get a one-click jump to the grant form, prefilled with this
                       row's tool and actual severity. -->
                  <div v-if="canCreateGrantFrom(log)" class="outcome-actions">
                    <button class="mc-btn mc-btn--secondary" @click="goCreateGrant(log)">
                      {{ t('security.audit.outcome.createGrant') }} →
                    </button>
                  </div>
                </div>
              </td>
            </tr>
          </template>
        </tbody>
      </table>
      <div v-if="!auditLogs.length" class="empty-state">{{ t('security.audit.noLogs') }}</div>
    </div>

    <!-- Pagination -->
    <div v-if="auditTotal > auditPageSize" class="pagination">
      <button
        class="mc-btn mc-btn--secondary icon-btn"
        :disabled="auditPage <= 1"
        :aria-label="t('common.pager.prev')"
        :title="t('common.pager.prev')"
        @click="auditPage--; loadAuditLogs()"
      >&laquo;</button>
      <span class="page-info">{{ auditPage }} / {{ Math.ceil(auditTotal / auditPageSize) }}</span>
      <button
        class="mc-btn mc-btn--secondary icon-btn"
        :disabled="auditPage >= Math.ceil(auditTotal / auditPageSize)"
        :aria-label="t('common.pager.next')"
        :title="t('common.pager.next')"
        @click="auditPage++; loadAuditLogs()"
      >&raquo;</button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { securityApi } from '@/api'
import { parseFindings, formatTime, truncateConvId } from '../composables/helpers'
import type { AuditLogEntry, AuditStats } from '@/types'

const { t } = useI18n()
const router = useRouter()

const auditLogs = ref<AuditLogEntry[]>([])
const auditStats = reactive<AuditStats>({ total: 0, blocked: 0, needsApproval: 0, allowed: 0 })
const auditPage = ref(1)
const auditPageSize = 20
const auditTotal = ref(0)
const auditFilters = reactive({ toolName: '', decision: '' })
const expandedRows = ref(new Set<string | number>())

// Audit config
const auditConfig = reactive({
  auditEnabled: true,
  auditMinSeverity: 'INFO',
  auditRetentionDays: 90,
})

async function loadAuditConfig() {
  try {
    const res: any = await securityApi.getGuardConfig()
    const data = res.data || {}
    auditConfig.auditEnabled = data.auditEnabled ?? true
    auditConfig.auditMinSeverity = data.auditMinSeverity || 'INFO'
    auditConfig.auditRetentionDays = data.auditRetentionDays ?? 90
  } catch {
    // ignore
  }
}

async function saveAuditConfig() {
  try {
    await securityApi.updateGuardConfig({
      auditEnabled: auditConfig.auditEnabled,
      auditMinSeverity: auditConfig.auditMinSeverity,
      auditRetentionDays: auditConfig.auditRetentionDays,
    })
  } catch {
    // ignore
  }
}

async function loadAuditLogs() {
  try {
    const params: any = {
      page: auditPage.value,
      size: auditPageSize,
    }
    if (auditFilters.toolName) params.toolName = auditFilters.toolName
    if (auditFilters.decision) params.decision = auditFilters.decision
    const res = await securityApi.listAuditLogs(params)
    auditLogs.value = res.data?.records || []
    auditTotal.value = Number(res.data?.total || 0)
  } catch {
    // ignore
  }
}

async function loadAuditStats() {
  try {
    const res: any = await securityApi.getAuditStats()
    Object.assign(auditStats, res.data || {})
  } catch {
    // ignore
  }
}

/**
 * Splits an auto_approve_outcome code into an i18n key plus params.
 * SEVERITY_CEILING carries detail as "SEVERITY_CEILING:LOW<HIGH";
 * FORCE_HUMAN carries the floor pattern as "FORCE_HUMAN:pattern".
 */
function parseOutcome(oc: string): { key: string; params: Record<string, string> } {
  if (oc.startsWith('SEVERITY_CEILING:')) {
    const [ceiling, actual] = oc.slice('SEVERITY_CEILING:'.length).split('<')
    return { key: 'SEVERITY_CEILING', params: { ceiling: ceiling || '?', actual: actual || '?' } }
  }
  if (oc.startsWith('FORCE_HUMAN')) {
    return { key: 'FORCE_HUMAN', params: {} }
  }
  return { key: oc, params: {} }
}

function outcomeText(oc: string): string {
  const { key, params } = parseOutcome(oc)
  const i18nKey = `security.audit.outcome.${key}`
  const txt = t(i18nKey, params)
  // vue-i18n echoes the key back when no message exists — fall back to the raw code.
  return txt === i18nKey ? oc : txt
}

function outcomeClass(oc: string): string {
  const { key } = parseOutcome(oc)
  if (key === 'AUTO_GRANT') return 'outcome-granted'
  if (key === 'HARD_BLOCK') return 'outcome-blocked'
  return 'outcome-denied'
}

/** Only misses fixable by creating a grant get the shortcut. */
function canCreateGrantFrom(log: AuditLogEntry): boolean {
  if (!log.autoApproveOutcome) return false
  const { key } = parseOutcome(log.autoApproveOutcome)
  return key === 'SEVERITY_CEILING' || key === 'NO_GRANT'
}

function goCreateGrant(log: AuditLogEntry) {
  router.push({
    name: 'SecurityAutoApprove',
    query: {
      create: '1',
      tool: log.toolName || '',
      severity: log.maxSeverity || '',
    },
  })
}

function provenanceFields(log: AuditLogEntry) {
  return [
    ['userMessageId', log.userMessageId],
    ['runId', log.runId],
    ['traceId', log.traceId],
    ['toolCallId', log.toolCallId],
    ['pendingId', log.pendingId],
  ]
    .filter((entry): entry is [string, string] => typeof entry[1] === 'string' && entry[1] !== '')
    .map(([key, value]) => ({ key, value }))
}

function hasProvenance(log: AuditLogEntry): boolean {
  return provenanceFields(log).length > 0
}

function canViewMessage(log: AuditLogEntry): boolean {
  return !!(log.userMessageId && log.agentId != null && log.conversationId)
}

function viewTriggeringMessage(log: AuditLogEntry) {
  if (!canViewMessage(log)) return
  router.push({
    name: 'Chat',
    query: {
      agentId: String(log.agentId),
      conversationId: String(log.conversationId),
      messageId: String(log.userMessageId),
    },
  })
}

function toggleExpand(id: string | number) {
  if (expandedRows.value.has(id)) {
    expandedRows.value.delete(id)
  } else {
    expandedRows.value.add(id)
  }
  expandedRows.value = new Set(expandedRows.value)
}

onMounted(async () => {
  await Promise.all([loadAuditConfig(), loadAuditLogs(), loadAuditStats()])
})
</script>

<style>
@import '../shared.css';
</style>

<style scoped>
/* Config Panel */
.config-panel {
  padding: 20px;
  margin-bottom: 24px;
}

.rules-table-wrapper { overflow-x: auto; }

.config-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--mc-text-primary);
  margin: 0 0 16px;
}

.config-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: 20px;
}

.config-item {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.config-item label {
  font-size: 13px;
  font-weight: 500;
  color: var(--mc-text-primary);
}

.config-label-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
}

.config-hint {
  font-size: 11px;
  color: var(--mc-text-tertiary);
  margin: 0;
}

.retention-input {
  max-width: 120px;
}

/* Toggle Switch */
.toggle-switch {
  position: relative;
  display: inline-block;
  width: 40px;
  height: 22px;
}

.toggle-switch input { opacity: 0; width: 0; height: 0; }

.toggle-slider {
  position: absolute;
  cursor: pointer;
  inset: 0;
  background: var(--mc-border);
  border-radius: 22px;
  transition: 0.2s;
}

.toggle-slider::before {
  content: '';
  position: absolute;
  width: 16px;
  height: 16px;
  left: 3px;
  bottom: 3px;
  background: var(--mc-bg-elevated);
  border-radius: 50%;
  transition: 0.2s;
}

.toggle-switch input:checked + .toggle-slider {
  background: var(--mc-accent);
}

.toggle-switch input:checked + .toggle-slider::before {
  transform: translateX(18px);
}

/* Stats Grid */
.stats-grid {
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: 16px;
  margin-bottom: 24px;
}

.audit-stat {
  padding: 16px 20px;
  text-align: center;
}

.stat-value { font-size: 28px; font-weight: 700; color: var(--mc-text-primary); }
.stat-label { font-size: 12px; color: var(--mc-text-tertiary); margin-top: 4px; }
.stat-blocked .stat-value { color: var(--audit-logs-stat-blocked-stat-value-text); }
.stat-approval .stat-value { color: var(--audit-logs-stat-approval-stat-value-text); }
.stat-allowed .stat-value { color: var(--audit-logs-stat-allowed-stat-value-text); }

/* Filters */
.filter-input {
  padding: 6px 12px;
  border: 1px solid var(--mc-border);
  border-radius: var(--mc-radius-sm);
  background: var(--mc-bg);
  color: var(--mc-text-primary);
  font-size: 13px;
  flex: 1;
  max-width: 200px;
}

.filter-select {
  padding: 6px 12px;
  border: 1px solid var(--mc-border);
  border-radius: var(--mc-radius-sm);
  background: var(--mc-bg);
  color: var(--mc-text-primary);
  font-size: 13px;
}

.icon-btn { padding: 0 12px; }

/* Audit table specific */
.rules-table .mc-btn { min-height: 28px; padding: 0 10px; font-size: 12px; }
.cell-time { font-size: 12px; color: var(--mc-text-tertiary); white-space: nowrap; }
.cell-conv { font-size: 12px; font-family: var(--mc-font-mono); color: var(--mc-text-tertiary); }
.tool-name-code {
  padding: 2px 6px;
  background: var(--mc-bg-sunken);
  border-radius: 4px;
  font-size: 12px;
}

.expanded-row td {
  padding: 0 14px 14px;
  background: var(--mc-bg-sunken);
}

.findings-detail {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.finding-item {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
}

.finding-category {
  font-family: var(--mc-font-mono);
  color: var(--mc-text-tertiary);
  font-size: 11px;
}

.finding-title { color: var(--mc-text-primary); }
.finding-remediation { color: var(--mc-text-tertiary); font-style: italic; }

/* Auto-approve outcome chip — sits under the decision badge. Three tones:
   granted (auto-approved), denied (fell back to human), blocked (safety floor). */
.outcome-chip {
  display: inline-block;
  margin-top: 4px;
  padding: 1px 8px;
  border-radius: 999px;
  font-size: 11px;
  line-height: 1.6;
  white-space: nowrap;
}
.outcome-granted { background: var(--audit-logs-outcome-granted-bg); color: var(--audit-logs-outcome-granted-text); }
.outcome-denied  { background: var(--audit-logs-outcome-denied-bg); color: var(--audit-logs-outcome-denied-text); }
.outcome-blocked { background: var(--audit-logs-outcome-blocked-bg); color: var(--audit-logs-outcome-blocked-text); }

.provenance-detail {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 8px 0;
}

.provenance-item {
  display: flex;
  align-items: baseline;
  gap: 10px;
  font-size: 12px;
}

.provenance-label {
  flex: 0 0 130px;
  color: var(--mc-text-tertiary);
}

.provenance-item code {
  color: var(--mc-text-primary);
  overflow-wrap: anywhere;
}

.historical-note {
  color: var(--mc-text-tertiary);
  font-size: 12px;
  font-style: italic;
}

.outcome-actions {
  margin-top: 8px;
}

.pagination {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12px;
  margin-top: 16px;
}

.page-info { font-size: 13px; color: var(--mc-text-tertiary); }
</style>
