<template>
  <section class="panel">
    <div class="panel-head">
      <div class="crumbs">
        <button class="crumb" :disabled="!path" @click="goRoot">{{ t('runWorkbench.files.root') }}</button>
        <template v-for="seg in segments" :key="seg.path">
          <span class="crumb-sep">/</span>
          <button class="crumb" @click="openPath(seg.path)">{{ seg.name }}</button>
        </template>
      </div>
      <div class="panel-tools">
        <button class="mc-btn mc-btn--secondary panel-tool-btn" :disabled="!path" @click="goUp">{{ t('runWorkbench.files.up') }}</button>
        <button class="mc-btn mc-btn--secondary panel-tool-btn" :disabled="loading" @click="loadDir(path)">{{ t('runWorkbench.refresh') }}</button>
      </div>
    </div>
    <div class="files-body">
      <div class="files-list">
        <div v-if="listError" class="panel-error">{{ listError }}</div>
        <div v-else-if="loading && !entries.length" class="panel-hint">{{ t('runWorkbench.files.loading') }}</div>
        <div v-else-if="!entries.length" class="panel-hint">{{ t('runWorkbench.files.empty') }}</div>
        <ul v-else>
          <li
            v-for="entry in entries"
            :key="entry.name"
            class="file-row"
            :class="{ active: preview?.path === joinPath(entry.name) }"
            @click="onEntry(entry)"
          >
            <span class="file-icon">{{ entry.type === 'dir' ? '▸' : '•' }}</span>
            <span class="file-name">{{ entry.name }}</span>
            <span class="file-size">{{ entry.type === 'dir' ? '' : formatBytes(entry.size) }}</span>
          </li>
        </ul>
      </div>
      <div class="files-preview">
        <div v-if="contentLoading" class="panel-hint">{{ t('runWorkbench.files.contentLoading') }}</div>
        <div v-else-if="contentError" class="panel-error">{{ contentError }}</div>
        <div v-else-if="!preview" class="panel-hint">{{ t('runWorkbench.files.selectHint') }}</div>
        <template v-else>
          <div class="preview-head">
            <span class="preview-path">{{ preview.path }}</span>
            <span class="preview-size">{{ formatBytes(preview.bytes) }}</span>
          </div>
          <pre class="preview-body">{{ preview.content }}</pre>
        </template>
      </div>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { runWorkbenchApi, type RunFileContent, type RunFileEntry } from '@/api'

const props = defineProps<{ runId: string }>()
const { t } = useI18n()

const path = ref('')
const entries = ref<RunFileEntry[]>([])
const loading = ref(false)
const listError = ref('')
const preview = ref<RunFileContent | null>(null)
const contentLoading = ref(false)
const contentError = ref('')

const segments = computed(() => {
  const parts = path.value ? path.value.split('/') : []
  return parts.map((name, idx) => ({ name, path: parts.slice(0, idx + 1).join('/') }))
})

function errorText(e: unknown) {
  return (e as Error)?.message || String(e)
}

function joinPath(name: string) {
  return path.value ? `${path.value}/${name}` : name
}

async function loadDir(target: string) {
  loading.value = true
  listError.value = ''
  try {
    const res = await runWorkbenchApi.files(props.runId, target || undefined)
    entries.value = (res.data as { entries?: RunFileEntry[] })?.entries ?? []
    path.value = target
  } catch (e) {
    entries.value = []
    listError.value = t('runWorkbench.files.listFailed', { msg: errorText(e) })
  } finally {
    loading.value = false
  }
}

async function onEntry(entry: RunFileEntry) {
  if (entry.type === 'dir') {
    await loadDir(joinPath(entry.name))
    return
  }
  const target = joinPath(entry.name)
  contentLoading.value = true
  contentError.value = ''
  try {
    const res = await runWorkbenchApi.fileContent(props.runId, target)
    preview.value = res.data as unknown as RunFileContent
  } catch (e) {
    preview.value = null
    contentError.value = t('runWorkbench.files.contentFailed', { path: target, msg: errorText(e) })
  } finally {
    contentLoading.value = false
  }
}

function openPath(target: string) {
  void loadDir(target)
}

function goRoot() {
  void loadDir('')
}

function goUp() {
  const parts = path.value.split('/')
  parts.pop()
  void loadDir(parts.join('/'))
}

function formatBytes(value?: number | string | null) {
  const bytes = Number(value)
  if (!Number.isFinite(bytes) || bytes <= 0) return ''
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(1)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}

onMounted(() => loadDir(''))
watch(() => props.runId, () => {
  preview.value = null
  contentError.value = ''
  void loadDir('')
})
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
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 8px 14px;
  border-bottom: 1px solid var(--mc-border-light);
}
.crumbs {
  display: flex;
  align-items: center;
  gap: 2px;
  flex-wrap: wrap;
  font-size: 12.5px;
  min-width: 0;
}
.crumb {
  border: none;
  background: transparent;
  color: inherit;
  cursor: pointer;
  font-size: 12.5px;
  padding: 2px 4px;
  border-radius: 4px;
}
.crumb:hover:not(:disabled) { background: var(--mc-bg-muted); }
.crumb:disabled { opacity: 0.6; cursor: default; }
.crumb-sep { opacity: 0.4; }
.panel-tools { display: flex; gap: 8px; }
.files-body {
  flex: 1;
  min-height: 0;
  display: grid;
  grid-template-columns: minmax(220px, 320px) minmax(0, 1fr);
}
.files-list {
  border-right: 1px solid var(--mc-border-light);
  overflow: auto;
  min-height: 0;
}
.files-list ul {
  list-style: none;
  margin: 0;
  padding: 4px 0;
}
.file-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 5px 12px;
  cursor: pointer;
  font-size: 12.5px;
}
.file-row:hover { background: var(--mc-bg-muted); }
.file-row.active { background: var(--mc-primary-bg); }
.file-icon { width: 14px; opacity: 0.6; }
.file-name { flex: 1; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.file-size { font-size: 11px; opacity: 0.6; }
.files-preview {
  min-height: 0;
  overflow: auto;
  padding: 10px 12px;
  display: flex;
  flex-direction: column;
}
.preview-head {
  display: flex;
  justify-content: space-between;
  gap: 10px;
  font-size: 12px;
  margin-bottom: 6px;
}
.preview-path { font-family: 'JetBrains Mono', Consolas, monospace; }
.preview-size { opacity: 0.6; }
.preview-body {
  flex: 1;
  margin: 0;
  padding: 10px;
  border-radius: 6px;
  background: var(--mc-bg-sunken);
  font-family: 'JetBrains Mono', Consolas, monospace;
  font-size: 11.5px;
  line-height: 1.5;
  white-space: pre-wrap;
  word-break: break-word;
  overflow: auto;
}
.panel-error {
  margin: 12px;
  padding: 10px 12px;
  border-radius: 8px;
  font-size: 13px;
  background: var(--workflows-errors-panel-bg);
  border: 1px solid var(--workflows-errors-panel-border);
}
.panel-hint { padding: 18px 14px; opacity: 0.7; font-size: 13px; }
.panel-tool-btn {
  min-height: 26px;
  padding: 0 10px;
  border-radius: 6px;
  font-size: 12.5px;
  font-weight: 500;
}
button:disabled { opacity: 0.5; cursor: not-allowed; }
@media (max-width: 860px) {
  .files-body { grid-template-columns: 1fr; grid-template-rows: minmax(160px, 40%) minmax(0, 1fr); }
  .files-list { border-right: none; border-bottom: 1px solid var(--mc-border-light); }
}
</style>
