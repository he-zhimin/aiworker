<template>
  <div class="mc-page-shell">
    <div class="mc-page-frame">
      <div class="mc-page-inner req-page">
        <div class="mc-page-header">
          <div class="mc-page-header__main">
            <div class="mc-page-kicker">{{ t('requirements.kicker') }}</div>
            <h1 class="mc-page-title">{{ t('requirements.title') }}</h1>
            <p class="mc-page-desc">{{ t('requirements.desc') }}</p>
          </div>
          <div class="mc-page-header__actions header-actions">
            <button class="mc-btn mc-btn--ghost" @click="openImport">{{ t('requirements.import.entry') }}</button>
            <button class="mc-btn mc-btn--ghost" :disabled="loading" @click="reload">{{ t('requirements.refresh') }}</button>
            <button class="mc-btn mc-btn--primary" @click="openCreate">{{ t('requirements.newRequirement') }}</button>
          </div>
        </div>

        <div class="req-filter">
          <label>
            <span>{{ t('requirements.filterLabel') }}</span>
            <select v-model="statusFilter" @change="reload">
              <option value="">{{ t('requirements.allStatuses') }}</option>
              <option v-for="status in STATUSES" :key="status" :value="status">
                {{ t('requirements.statuses.' + status) }}
              </option>
            </select>
          </label>
          <span class="req-count">{{ t('requirements.count', { n: requirements.length }) }}</span>
        </div>

        <div v-if="error" class="panel-error">{{ error }}</div>

        <div class="req-table-wrap mc-table-container">
          <table class="wb-table">
            <thead>
              <tr>
                <th>{{ t('requirements.columns.title') }}</th>
                <th>{{ t('requirements.columns.status') }}</th>
                <th>{{ t('requirements.columns.source') }}</th>
                <th>{{ t('requirements.columns.workflow') }}</th>
                <th>{{ t('requirements.columns.updated') }}</th>
                <th></th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="req in requirements" :key="req.id" class="req-row" @click="openDetail(req)">
                <td class="cell-title">{{ req.title }}</td>
                <td><span class="status-badge" :class="'st-' + req.status">{{ t('requirements.statuses.' + req.status, req.status) }}</span></td>
                <td>{{ req.source || '-' }}</td>
                <td>{{ req.workflowId ?? '-' }}</td>
                <td class="cell-time">{{ formatTime(req.updateTime || req.createTime) }}</td>
                <td class="cell-action">
                  <button class="mc-btn mc-btn--ghost btn-link" @click.stop="openDetail(req)">{{ t('requirements.open') }}</button>
                </td>
              </tr>
              <tr v-if="!requirements.length && !loading">
                <td colspan="6" class="empty-row">{{ t('requirements.empty') }}</td>
              </tr>
            </tbody>
          </table>
        </div>
      </div>
    </div>

    <!-- Detail drawer -->
    <div v-if="selected" class="drawer-overlay" @click.self="closeDetail">
      <aside class="drawer">
        <header class="drawer-head">
          <div>
            <div class="drawer-kicker">{{ t('requirements.detail.kicker') }}</div>
            <h2 class="drawer-title">{{ selected.title }}</h2>
          </div>
          <button class="modal-close" @click="closeDetail">&times;</button>
        </header>

        <div class="drawer-body">
          <dl class="meta-grid">
            <div><dt>{{ t('requirements.columns.status') }}</dt><dd><span class="status-badge" :class="'st-' + selected.status">{{ t('requirements.statuses.' + selected.status, selected.status) }}</span></dd></div>
            <div><dt>{{ t('requirements.columns.source') }}</dt><dd>{{ selected.source || '-' }}</dd></div>
            <div><dt>{{ t('requirements.detail.owner') }}</dt><dd>{{ selected.ownerId ?? '-' }}</dd></div>
            <div><dt>{{ t('requirements.columns.workflow') }}</dt><dd>{{ selected.workflowId ?? '-' }}</dd></div>
            <div><dt>{{ t('requirements.create.baseBranchField') }}</dt><dd>{{ selected.baseBranch || '-' }}</dd></div>
            <div><dt>{{ t('requirements.create.workBranchField') }}</dt><dd>{{ selected.workBranch || '-' }}</dd></div>
            <div><dt>{{ t('requirements.detail.conversation') }}</dt><dd>{{ selected.conversationId ?? '-' }}</dd></div>
            <div><dt>{{ t('requirements.detail.created') }}</dt><dd>{{ formatTime(selected.createTime) }}</dd></div>
            <div><dt>{{ t('requirements.detail.completed') }}</dt><dd>{{ formatTime(selected.completedAt) }}</dd></div>
          </dl>
          <p v-if="selected.description" class="req-desc">{{ selected.description }}</p>

          <div class="drawer-actions">
            <button v-if="selected.workflowId" class="mc-btn mc-btn--primary" :disabled="busy" @click="runRequirement">{{ t('requirements.detail.runWorkflow') }}</button>
            <button class="mc-btn mc-btn--ghost" :disabled="busy" @click="syncDeliveries">{{ t('requirements.detail.sync') }}</button>
            <button
              v-if="selected.status !== 'completed' && selected.status !== 'cancelled'"
              class="mc-btn mc-btn--danger" :disabled="busy" @click="cancelRequirement"
            >{{ t('requirements.detail.cancel') }}</button>
          </div>

          <section class="deliveries">
            <div class="section-head">
              <h3>{{ t('requirements.detail.deliveries', { n: deliveries.length }) }}</h3>
              <button class="mc-btn mc-btn--ghost" @click="deliveryFormOpen = !deliveryFormOpen">
                {{ deliveryFormOpen ? t('requirements.detail.hideForm') : t('requirements.detail.addDelivery') }}
              </button>
            </div>

            <form v-if="deliveryFormOpen" class="delivery-form" @submit.prevent="openDelivery">
              <div class="form-row">
                <label>{{ t('requirements.delivery.projectId') }}<input v-model="deliveryForm.projectId" placeholder="123" /></label>
                <label>{{ t('requirements.delivery.sourceBranch') }}<input v-model="deliveryForm.sourceBranch" placeholder="feature/xyz" /></label>
                <label>{{ t('requirements.delivery.targetBranch') }}<input v-model="deliveryForm.targetBranch" placeholder="main" /></label>
              </div>
              <div class="form-row">
                <label>{{ t('requirements.delivery.title') }}<input v-model="deliveryForm.title" /></label>
                <label>{{ t('requirements.delivery.workflowRunId') }}<input v-model="deliveryForm.workflowRunId" placeholder="456" /></label>
              </div>
              <label class="full">{{ t('requirements.delivery.description') }}<input v-model="deliveryForm.description" /></label>
              <button class="mc-btn mc-btn--primary" type="submit" :disabled="busy">{{ t('requirements.delivery.submit') }}</button>
            </form>

            <div v-if="!deliveries.length" class="panel-hint">{{ t('requirements.detail.noDeliveries') }}</div>
            <ul v-else class="delivery-list">
              <li v-for="d in deliveries" :key="d.id" class="delivery-row">
                <div class="delivery-line">
                  <span class="status-badge">{{ d.state }}</span>
                  <span class="delivery-provider">{{ d.provider || d.repoUrl || '-' }}</span>
                  <span class="delivery-branch">{{ d.sourceBranch || '?' }} → {{ d.targetBranch || '?' }}</span>
                </div>
                <div class="delivery-meta">
                  <span v-if="d.prNumber != null">
                    {{ t('requirements.delivery.pr') }}
                    <a v-if="safeUrl(d.prUrl)" :href="d.prUrl!" target="_blank" rel="noopener noreferrer">#{{ d.prNumber }}</a>
                    <span v-else>#{{ d.prNumber }}</span>
                  </span>
                  <span v-if="d.mergedAt">{{ t('requirements.delivery.mergedAt') }}: {{ formatTime(d.mergedAt) }}</span>
                  <span v-if="d.lastSyncedAt">{{ t('requirements.delivery.lastSync') }}: {{ formatTime(d.lastSyncedAt) }}</span>
                  <span v-if="d.workflowRunId">{{ t('requirements.columns.workflow') }}: {{ d.workflowRunId }}</span>
                </div>
              </li>
            </ul>
          </section>
        </div>
      </aside>
    </div>

    <!-- Create modal -->
    <div v-if="createOpen" class="modal-overlay" @click.self="createOpen = false">
      <div class="modal">
        <header class="modal-head"><h2>{{ t('requirements.create.title') }}</h2><button class="modal-close" @click="createOpen = false">&times;</button></header>
        <form class="modal-body" @submit.prevent="createRequirement">
          <label class="field">{{ t('requirements.create.titleField') }} *
            <input v-model="createForm.title" class="form-input" :placeholder="t('requirements.create.titlePlaceholder')" />
          </label>
          <label class="field">{{ t('requirements.create.descField') }}
            <textarea v-model="createForm.description" class="form-input" rows="4" />
          </label>
          <label class="field">{{ t('requirements.create.projectField') }}
            <select v-model="createForm.projectId" class="form-input">
              <option value="">{{ optionsLoading
                  ? t('requirements.create.optionsLoading')
                  : t('requirements.create.projectPlaceholder') }}</option>
              <option v-for="p in projectOptions" :key="p.id" :value="String(p.id)">{{ p.label }}</option>
            </select>
          </label>
          <label class="field">{{ t('requirements.create.workflowField') }}
            <select v-model="createForm.workflowId" class="form-input">
              <option value="">{{ t('requirements.create.workflowPlaceholder') }}</option>
              <option v-for="w in workflowOptions" :key="w.id" :value="String(w.id)">
                {{ w.name }}{{ w.latestRevisionId
                    ? ` · v${w.latestRevisionNumber ?? '?'}`
                    : ` · ${t('requirements.create.workflowDraft')}` }}
              </option>
            </select>
          </label>
          <p v-if="selectedCreateWorkflow && !selectedCreateWorkflow.latestRevisionId"
             class="field-hint">{{ t('requirements.create.workflowUnpublishedHint') }}</p>
          <div class="form-row">
            <label class="field">{{ t('requirements.create.baseBranchField') }}
              <input v-model="createForm.baseBranch" class="form-input" placeholder="prd / main" />
            </label>
            <label class="field">{{ t('requirements.create.workBranchField') }}
              <input v-model="createForm.workBranch" class="form-input" placeholder="feature/srm-xxx" />
            </label>
          </div>
          <div class="modal-actions">
            <button type="button" class="mc-btn mc-btn--ghost" @click="createOpen = false">{{ t('common.cancel') }}</button>
            <button type="submit" class="mc-btn mc-btn--primary" :disabled="busy">{{ t('requirements.create.submit') }}</button>
          </div>
        </form>
      </div>
    </div>

    <!-- Import modal -->
    <div v-if="importOpen" class="modal-overlay" @click.self="importOpen = false">
      <div class="modal">
        <header class="modal-head"><h2>{{ t('requirements.import.title') }}</h2><button class="modal-close" @click="importOpen = false">&times;</button></header>
        <form class="modal-body" @submit.prevent="importIssue">
          <label class="field">{{ t('requirements.import.source') }}
            <input v-model="importForm.source" class="form-input" placeholder="github" />
          </label>
          <label class="field">{{ t('requirements.import.externalId') }} *
            <input v-model="importForm.externalId" class="form-input" placeholder="owner/repo#123" />
          </label>
          <label class="field">{{ t('requirements.import.url') }}
            <input v-model="importForm.url" class="form-input" placeholder="https://github.com/..." />
          </label>
          <label class="field">{{ t('requirements.import.issueTitle') }}
            <input v-model="importForm.title" class="form-input" />
          </label>
          <div class="modal-actions">
            <button type="button" class="mc-btn mc-btn--ghost" @click="importOpen = false">{{ t('common.cancel') }}</button>
            <button type="submit" class="mc-btn mc-btn--primary" :disabled="busy">{{ t('requirements.import.submit') }}</button>
          </div>
        </form>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { mcConfirm } from '@/components/common/useConfirm'
import { mcToast } from '@/composables/useMcToast'
import {
  businessDomainApi,
  codeProjectApi,
  requirementApi,
  workflowApi,
  type BusinessDomain,
  type CodeProject,
  type Requirement,
  type RequirementCreatePayload,
  type RequirementDelivery,
  type RequirementDeliveryPayload,
  type WorkflowSummary,
} from '@/api'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'

const { t } = useI18n()
const workspaceStore = useWorkspaceStore()
const workspaceId = computed(() => workspaceStore.currentWorkspaceId)

const STATUSES = ['open', 'delivering', 'completed', 'cancelled'] as const

const requirements = ref<Requirement[]>([])
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const statusFilter = ref('')

const selected = ref<Requirement | null>(null)
const deliveries = ref<RequirementDelivery[]>([])
const deliveryFormOpen = ref(false)
const deliveryForm = ref({
  projectId: '',
  sourceBranch: '',
  targetBranch: '',
  title: '',
  description: '',
  workflowRunId: '',
})

const createOpen = ref(false)
const createForm = ref({
  title: '', description: '', projectId: '', workflowId: '', baseBranch: '', workBranch: '',
})
const projectOptions = ref<Array<{ id: number | string; label: string }>>([])
const workflowOptions = ref<WorkflowSummary[]>([])
const optionsLoading = ref(false)
const selectedCreateWorkflow = computed(() =>
  workflowOptions.value.find((w) => String(w.id) === createForm.value.workflowId) ?? null)
const importOpen = ref(false)
const importForm = ref({ source: 'github', externalId: '', url: '', title: '' })

function errorText(e: unknown) {
  return (e as Error)?.message || String(e)
}

function formatTime(iso?: string | null) {
  if (!iso) return '-'
  return iso.replace('T', ' ').slice(0, 19)
}

function safeUrl(url?: string | null) {
  return url && /^https?:\/\//i.test(url) ? url : ''
}

async function reload() {
  loading.value = true
  error.value = ''
  try {
    const res = await requirementApi.list(statusFilter.value || undefined)
    requirements.value = (res.data as Requirement[]) ?? []
  } catch (e) {
    error.value = t('requirements.loadFailed', { msg: errorText(e) })
  } finally {
    loading.value = false
  }
}

async function openDetail(req: Requirement) {
  selected.value = req
  deliveryFormOpen.value = false
  deliveryForm.value = {
    projectId: req.projectId != null ? String(req.projectId) : '',
    sourceBranch: '',
    targetBranch: '',
    title: '',
    description: '',
    workflowRunId: '',
  }
  await loadDeliveries(req.id)
}

function closeDetail() {
  selected.value = null
  deliveries.value = []
}

async function loadDeliveries(id: number | string) {
  try {
    const res = await requirementApi.deliveries(id)
    deliveries.value = (res.data as RequirementDelivery[]) ?? []
  } catch (e) {
    deliveries.value = []
    mcToast.error(t('requirements.detail.loadDeliveriesFailed', { msg: errorText(e) }))
  }
}

async function refreshSelected() {
  if (!selected.value) return
  try {
    const res = await requirementApi.get(selected.value.id)
    selected.value = res.data as unknown as Requirement
  } catch {
    // keep the stale row; list reload below reports the real error
  }
}

function openCreate() {
  createForm.value = {
    title: '', description: '', projectId: '', workflowId: '', baseBranch: '', workBranch: '',
  }
  createOpen.value = true
  void loadBindOptions()
}

async function loadBindOptions() {
  if (!workspaceId.value) return
  optionsLoading.value = true
  try {
    const [wfRes, domainRes] = await Promise.all([
      workflowApi.list(workspaceId.value),
      businessDomainApi.list(),
    ])
    workflowOptions.value = (wfRes.data as WorkflowSummary[]) ?? []
    // Provisioning gives each business domain its own workspace; only the
    // domains backing the current workspace can own a bindable code project.
    const domains = ((domainRes.data as BusinessDomain[]) ?? [])
      .filter((d) => String(d.workspaceId) === String(workspaceId.value) && d.enabled !== 0)
    const perDomain = await Promise.all(domains.map(async (domain) => {
      try {
        const res = await codeProjectApi.list(domain.id)
        return ((res.data as CodeProject[]) ?? [])
          .filter((p) => p.enabled !== 0)
          .map((p) => ({ id: p.id, label: `${p.name} · ${domain.name}` }))
      } catch {
        return []
      }
    }))
    projectOptions.value = perDomain.flat()
  } catch (e) {
    console.warn('load requirement bind options failed', e)
    workflowOptions.value = []
    projectOptions.value = []
  } finally {
    optionsLoading.value = false
  }
}

async function createRequirement() {
  const title = createForm.value.title.trim()
  if (!title) {
    mcToast.error(t('requirements.create.titleRequired'))
    return
  }
  busy.value = true
  try {
    const payload: RequirementCreatePayload = {
      title,
      description: createForm.value.description.trim() || undefined,
    }
    if (createForm.value.projectId) payload.projectId = createForm.value.projectId
    if (createForm.value.workflowId) payload.workflowId = createForm.value.workflowId
    if (createForm.value.baseBranch.trim()) payload.baseBranch = createForm.value.baseBranch.trim()
    if (createForm.value.workBranch.trim()) payload.workBranch = createForm.value.workBranch.trim()
    const res = await requirementApi.create(payload)
    const created = res.data as unknown as Requirement
    mcToast.success(t('requirements.create.created', { id: created?.id ?? '' }))
    createOpen.value = false
    await reload()
    if (created?.id != null) {
      void openDetail(created)
    }
  } catch (e) {
    mcToast.error(t('requirements.create.failed', { msg: errorText(e) }))
  } finally {
    busy.value = false
  }
}

async function runRequirement() {
  const req = selected.value
  if (!req?.workflowId) {
    mcToast.error(t('requirements.detail.runNoWorkflow'))
    return
  }
  busy.value = true
  try {
    const res = await workflowApi.runNow(Number(req.workflowId), {
      requirementId: req.id,
      projectId: req.projectId ?? undefined,
      requirement: req.description || req.title,
      branch: req.workBranch ?? undefined,
      sourceBranch: req.baseBranch ?? undefined,
    })
    const run = res.data as unknown as { runId?: number | string }
    mcToast.success(t('requirements.detail.runStarted', { id: run?.runId ?? '' }))
  } catch (e) {
    mcToast.error(t('requirements.detail.runFailed', { msg: errorText(e) }))
  } finally {
    busy.value = false
  }
}

function openImport() {
  importForm.value = { source: 'github', externalId: '', url: '', title: '' }
  importOpen.value = true
}

async function importIssue() {
  const externalId = importForm.value.externalId.trim()
  if (!externalId) {
    mcToast.error(t('requirements.import.externalIdRequired'))
    return
  }
  busy.value = true
  try {
    const res = await requirementApi.importGithub({
      source: importForm.value.source.trim() || 'github',
      externalId,
      url: importForm.value.url.trim() || undefined,
      title: importForm.value.title.trim() || undefined,
    })
    const created = res.data as unknown as Requirement
    mcToast.success(t('requirements.import.imported', { id: created?.id ?? '' }))
    importOpen.value = false
    await reload()
    if (created?.id != null) {
      void openDetail(created)
    }
  } catch (e) {
    mcToast.error(t('requirements.import.failed', { msg: errorText(e) }))
  } finally {
    busy.value = false
  }
}

async function openDelivery() {
  if (!selected.value) return
  const form = deliveryForm.value
  const payload: RequirementDeliveryPayload = {}
  if (form.projectId.trim()) payload.projectId = form.projectId.trim()
  if (form.sourceBranch.trim()) payload.sourceBranch = form.sourceBranch.trim()
  if (form.targetBranch.trim()) payload.targetBranch = form.targetBranch.trim()
  if (form.title.trim()) payload.title = form.title.trim()
  if (form.description.trim()) payload.description = form.description.trim()
  if (form.workflowRunId.trim()) payload.workflowRunId = form.workflowRunId.trim()

  busy.value = true
  try {
    await requirementApi.openDelivery(selected.value.id, payload)
    mcToast.success(t('requirements.delivery.opened'))
    deliveryForm.value = { projectId: '', sourceBranch: '', targetBranch: '', title: '', description: '', workflowRunId: '' }
    deliveryFormOpen.value = false
    await loadDeliveries(selected.value.id)
    await refreshSelected()
    await reload()
  } catch (e) {
    mcToast.error(t('requirements.delivery.openFailed', { msg: errorText(e) }))
  } finally {
    busy.value = false
  }
}

async function syncDeliveries() {
  if (!selected.value) return
  busy.value = true
  try {
    const res = await requirementApi.syncDeliveries(selected.value.id)
    const result = (res.data ?? {}) as { total?: number; merged?: number; failed?: number; requirementStatus?: string }
    mcToast.success(t('requirements.detail.syncOk', {
      total: result.total ?? 0,
      merged: result.merged ?? 0,
      failed: result.failed ?? 0,
    }))
    await loadDeliveries(selected.value.id)
    await refreshSelected()
    await reload()
  } catch (e) {
    mcToast.error(t('requirements.detail.syncFailed', { msg: errorText(e) }))
  } finally {
    busy.value = false
  }
}

async function cancelRequirement() {
  if (!selected.value) return
  const ok = await mcConfirm({
    title: t('requirements.detail.cancelConfirmTitle'),
    message: t('requirements.detail.cancelConfirmMessage', { title: selected.value.title, id: selected.value.id }),
    confirmText: t('requirements.detail.cancel'),
    tone: 'danger',
  })
  if (!ok) return
  busy.value = true
  try {
    const res = await requirementApi.cancel(selected.value.id)
    const updated = res.data as unknown as Requirement
    mcToast.success(t('requirements.detail.cancelOk'))
    if (updated?.id != null) selected.value = updated
    await reload()
  } catch (e) {
    mcToast.error(t('requirements.detail.cancelFailed', { msg: errorText(e) }))
  } finally {
    busy.value = false
  }
}

onMounted(() => {
  void reload()
  void loadBindOptions()
})
</script>

<style scoped>
.req-page {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
  flex: 1;
}
.req-page :deep(.mc-page-header) {
  align-items: center;
  margin-bottom: 6px;
  flex-shrink: 0;
}
.header-actions { display: flex; gap: 8px; flex-wrap: wrap; }
.req-filter {
  display: flex;
  align-items: center;
  gap: 16px;
  font-size: 12.5px;
}
.req-filter label { display: flex; align-items: center; gap: 6px; }
.req-filter select {
  padding: 4px 8px;
  border: 1px solid var(--mc-border);
  border-radius: 6px;
  background: transparent;
  color: inherit;
  font-size: 12.5px;
}
.req-count { opacity: 0.6; }
.req-table-wrap {
  flex: 1;
  min-height: 0;
  overflow: auto;
  border: 1px solid var(--mc-border-light);
  border-radius: var(--mc-radius-lg);
  background: var(--mc-bg-elevated);
}
.wb-table { width: 100%; border-collapse: collapse; font-size: 12.5px; }
.wb-table th,
.wb-table td {
  padding: 9px 12px;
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
.req-row { cursor: pointer; }
.req-row:hover { background: var(--mc-bg-muted); }
.cell-title { font-weight: 500; max-width: 360px; overflow: hidden; text-overflow: ellipsis; }
.cell-time { font-family: 'JetBrains Mono', Consolas, monospace; font-size: 11px; }
.cell-action { text-align: right; }
.empty-row { text-align: center; opacity: 0.6; }
.wb-table td.empty-row { padding: 28px 12px; }
.status-badge {
  text-transform: uppercase;
  font-size: 10px;
  letter-spacing: 0.04em;
  padding: 2px 7px;
  border-radius: 4px;
  background: var(--mc-bg-muted);
}
.status-badge.st-open { background: var(--workflows-state-running-bg); color: var(--workflows-state-running-text); }
.status-badge.st-delivering { background: var(--workflows-state-paused-bg); color: var(--workflows-state-paused-text); }
.status-badge.st-completed { background: var(--workflows-state-succeeded-bg); color: var(--workflows-state-succeeded-text); }
.status-badge.st-cancelled { background: var(--workflows-state-skipped-bg); color: var(--workflows-state-skipped-text); }
.panel-error {
  padding: 10px 12px;
  border-radius: 8px;
  font-size: 13px;
  background: var(--workflows-errors-panel-bg);
  border: 1px solid var(--workflows-errors-panel-border);
}
.panel-hint { padding: 16px 4px; opacity: 0.7; font-size: 13px; }

.drawer-overlay {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.42);
  z-index: 1200;
  display: flex;
  justify-content: flex-end;
}
.drawer {
  width: min(560px, 94vw);
  height: 100%;
  background: var(--mc-bg-elevated);
  border-left: 1px solid var(--mc-border);
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.drawer-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 10px;
  padding: 16px 18px;
  border-bottom: 1px solid var(--mc-border-light);
}
.drawer-kicker {
  font-size: 10px;
  text-transform: uppercase;
  letter-spacing: 0.08em;
  opacity: 0.6;
}
.drawer-title { margin: 2px 0 0; font-size: 18px; }
.drawer-body {
  flex: 1;
  overflow: auto;
  padding: 16px 18px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.meta-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(150px, 1fr));
  gap: 10px 16px;
  margin: 0;
}
.meta-grid dt {
  font-size: 10px;
  text-transform: uppercase;
  letter-spacing: 0.04em;
  opacity: 0.6;
}
.meta-grid dd { margin: 2px 0 0; font-size: 13px; }
.req-desc {
  margin: 0;
  padding: 10px 12px;
  border-radius: 8px;
  background: var(--mc-bg-sunken);
  font-size: 12.5px;
  white-space: pre-wrap;
  word-break: break-word;
}
.drawer-actions { display: flex; gap: 8px; flex-wrap: wrap; }
.section-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 10px;
}
.section-head h3 { margin: 0; font-size: 14px; }
.delivery-list {
  list-style: none;
  margin: 10px 0 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.delivery-row {
  border: 1px solid var(--mc-border-light);
  border-radius: 8px;
  padding: 8px 10px;
  background: var(--mc-bg-sunken);
}
.delivery-line { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; font-size: 12.5px; }
.delivery-provider { font-weight: 500; }
.delivery-branch { font-family: 'JetBrains Mono', Consolas, monospace; font-size: 11px; opacity: 0.8; }
.delivery-meta { display: flex; flex-wrap: wrap; gap: 4px 14px; margin-top: 4px; font-size: 11px; opacity: 0.75; }
.delivery-meta a { color: var(--mc-primary); }
.delivery-form {
  margin-top: 10px;
  padding: 10px;
  border: 1px dashed var(--mc-border);
  border-radius: 8px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.form-row { display: flex; gap: 8px; flex-wrap: wrap; }
.form-row label { flex: 1; min-width: 140px; }
.delivery-form label {
  display: flex;
  flex-direction: column;
  gap: 3px;
  font-size: 11px;
  opacity: 0.9;
}
.delivery-form input {
  padding: 5px 8px;
  border: 1px solid var(--mc-border);
  border-radius: 6px;
  background: transparent;
  color: inherit;
  font-size: 12px;
}
.delivery-form .full { width: 100%; }
.modal-overlay {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.42);
  z-index: 1300;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 16px;
}
.modal {
  width: min(480px, 96vw);
  background: var(--mc-bg-elevated);
  border: 1px solid var(--mc-border);
  border-radius: 12px;
  overflow: hidden;
}
.modal-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 14px 16px;
  border-bottom: 1px solid var(--mc-border-light);
}
.modal-head h2 { margin: 0; font-size: 16px; }
.modal-close {
  border: none;
  background: transparent;
  color: inherit;
  font-size: 20px;
  line-height: 1;
  cursor: pointer;
  opacity: 0.7;
}
.modal-body {
  padding: 14px 16px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  font-size: 12px;
}
.field-hint {
  margin: -4px 0 0;
  font-size: 11px;
  color: var(--mc-text-muted, #888);
}
.form-input {
  padding: 6px 9px;
  border: 1px solid var(--mc-border);
  border-radius: 6px;
  background: transparent;
  color: inherit;
  font-size: 13px;
  font-family: inherit;
}
.modal-actions {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  margin-top: 4px;
}
.btn-link {
  color: var(--mc-primary);
  font-size: 12.5px;
}
</style>
