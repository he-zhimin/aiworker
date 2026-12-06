<template>
  <section class="panel">
    <div class="panel-head">
      <span>{{ t('runWorkbench.checkpoints.header', { count: checkpoints.length }) }}</span>
      <div class="panel-tools">
        <input
          v-if="isAdmin"
          v-model="label"
          class="label-input"
          :placeholder="t('runWorkbench.checkpoints.labelPlaceholder')"
          @keyup.enter="create"
        />
        <button v-if="isAdmin" class="mc-btn mc-btn--primary panel-btn" :disabled="busy" @click="create">
          {{ t('runWorkbench.checkpoints.create') }}
        </button>
        <button class="mc-btn mc-btn--secondary panel-btn" :disabled="loading" @click="reload">{{ t('runWorkbench.refresh') }}</button>
      </div>
    </div>
    <div v-if="error" class="panel-error">{{ error }}</div>
    <div v-else-if="loading && !checkpoints.length" class="panel-hint">{{ t('runWorkbench.checkpoints.loading') }}</div>
    <div v-else-if="!checkpoints.length" class="panel-hint">{{ t('runWorkbench.checkpoints.empty') }}</div>
    <div v-else class="table-scroll">
      <table class="wb-table">
        <thead>
          <tr>
            <th>{{ t('runWorkbench.checkpoints.label') }}</th>
            <th>{{ t('runWorkbench.checkpoints.state') }}</th>
            <th class="col-num">{{ t('runWorkbench.checkpoints.files') }}</th>
            <th class="col-num">{{ t('runWorkbench.checkpoints.size') }}</th>
            <th>{{ t('runWorkbench.checkpoints.created') }}</th>
            <th>{{ t('runWorkbench.checkpoints.expires') }}</th>
            <th v-if="isAdmin"></th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="cp in checkpoints" :key="cp.id">
            <td class="cell-label">{{ cp.label || '-' }}</td>
            <td><span class="state-badge">{{ cp.state }}</span></td>
            <td class="col-num">{{ cp.fileCount ?? '-' }}</td>
            <td class="col-num">{{ formatBytes(cp.byteSize) }}</td>
            <td class="cell-time">{{ formatTime(cp.createTime) }}</td>
            <td class="cell-time">{{ formatTime(cp.expiresAt) }}</td>
            <td v-if="isAdmin">
              <button class="mc-btn mc-btn--ghost panel-btn" :disabled="busy" @click="restore(cp)">
                {{ t('runWorkbench.checkpoints.restore') }}
              </button>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { mcConfirm } from '@/components/common/useConfirm'
import { mcToast } from '@/composables/useMcToast'
import { runWorkbenchApi, type RunCheckpoint } from '@/api'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'

const props = defineProps<{ runId: string }>()
const { t } = useI18n()
const workspaceStore = useWorkspaceStore()

const checkpoints = ref<RunCheckpoint[]>([])
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const label = ref('')

const isAdmin = computed(() => workspaceStore.isGlobalAdmin)

function errorText(e: unknown) {
  return (e as Error)?.message || String(e)
}

async function reload() {
  if (!props.runId) return
  loading.value = true
  try {
    const res = await runWorkbenchApi.checkpoints(props.runId)
    checkpoints.value = (res.data as RunCheckpoint[]) ?? []
    error.value = ''
  } catch (e) {
    error.value = t('runWorkbench.checkpoints.loadFailed', { msg: errorText(e) })
  } finally {
    loading.value = false
  }
}

async function create() {
  busy.value = true
  try {
    await runWorkbenchApi.createCheckpoint(props.runId, label.value.trim() || undefined)
    label.value = ''
    mcToast.success(t('runWorkbench.checkpoints.createdOk'))
    await reload()
  } catch (e) {
    mcToast.error(t('runWorkbench.checkpoints.createdFailed', { msg: errorText(e) }))
  } finally {
    busy.value = false
  }
}

async function restore(cp: RunCheckpoint) {
  const ok = await mcConfirm({
    title: t('runWorkbench.checkpoints.restoreConfirmTitle'),
    message: t('runWorkbench.checkpoints.restoreConfirmMessage', { label: cp.label || cp.id }),
    confirmText: t('runWorkbench.checkpoints.restore'),
    tone: 'danger',
  })
  if (!ok) return
  busy.value = true
  try {
    await runWorkbenchApi.restoreCheckpoint(props.runId, cp.id)
    mcToast.success(t('runWorkbench.checkpoints.restoredOk'))
  } catch (e) {
    mcToast.error(t('runWorkbench.checkpoints.restoredFailed', { msg: errorText(e) }))
  } finally {
    busy.value = false
  }
}

function formatTime(iso?: string | null) {
  if (!iso) return '-'
  return iso.replace('T', ' ').slice(0, 19)
}

function formatBytes(value?: number | string | null) {
  const bytes = Number(value)
  if (!Number.isFinite(bytes) || bytes <= 0) return '-'
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}

onMounted(reload)
watch(() => props.runId, reload)

defineExpose({ reload })
</script>

<style scoped>
.panel {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  border: 1px solid var(--mc-card-border);
  border-radius: var(--mc-radius-md);
  background: var(--mc-card-bg);
  overflow: hidden;
}
.panel-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 10px 14px;
  border-bottom: 1px solid var(--mc-border-light);
  font-size: 13px;
  font-weight: 600;
}
.panel-tools {
  display: flex;
  align-items: center;
  gap: 8px;
  font-weight: 400;
}
.panel-btn {
  min-height: 30px;
  padding: 0 12px;
  font-size: 12.5px;
}
.label-input {
  padding: 4px 8px;
  border: 1px solid var(--mc-border);
  border-radius: var(--mc-radius-sm);
  background: var(--mc-card-bg);
  color: var(--mc-text-primary);
  font-size: 12px;
  width: 180px;
}
.label-input:focus {
  border-color: var(--mc-primary);
  outline: none;
}
.label-input:focus-visible {
  outline: 2px solid var(--mc-primary);
  outline-offset: 2px;
}
.panel-error {
  margin: 12px;
  padding: 10px 12px;
  border-radius: var(--mc-radius-md);
  font-size: 13px;
  color: var(--mc-danger);
  background: var(--mc-danger-bg);
  border: 1px solid var(--mc-danger-border);
}
.panel-hint {
  padding: 24px;
  color: var(--mc-text-secondary);
  font-size: 13px;
}
.table-scroll { flex: 1; overflow: auto; }
.wb-table { width: 100%; border-collapse: collapse; font-size: 12.5px; }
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
  background: var(--mc-bg-muted);
  color: var(--mc-text-secondary);
  font-size: 11px;
  text-transform: uppercase;
  letter-spacing: 0.04em;
}
.col-num { text-align: right; }
.cell-label { font-weight: 500; }
.cell-time { font-family: var(--mc-font-mono); font-size: 11px; color: var(--mc-text-secondary); }
.state-badge {
  text-transform: uppercase;
  font-size: 10px;
  letter-spacing: 0.04em;
  padding: 2px 6px;
  border-radius: var(--mc-radius-sm);
  background: var(--mc-bg-muted);
  color: var(--mc-text-secondary);
}
</style>
