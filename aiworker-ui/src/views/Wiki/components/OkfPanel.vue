<template>
  <div class="okf-panel">
    <header class="panel-header">
      <div class="header-text">
        <h3 class="panel-title">{{ t('wiki.okf.title') }}</h3>
        <p class="panel-desc">{{ t('wiki.okf.desc') }}</p>
      </div>
      <div class="header-actions">
        <button class="mc-btn mc-btn--secondary" :disabled="exporting || !store.currentKB" @click="onExport">
          <el-icon v-if="exporting" class="is-loading"><Loading /></el-icon>
          {{ t('wiki.okf.export') }}
        </button>
        <button class="mc-btn mc-btn--secondary" :disabled="importing || !store.currentKB" @click="pickFile">
          {{ importing ? t('wiki.okf.importing') : t('wiki.okf.import') }}
        </button>
        <input ref="fileInput" type="file" accept=".zip,.md,.markdown" class="hidden-input" @change="onFileChange" />
      </div>
    </header>

    <p v-if="importResult" class="result-line">
      {{ t('wiki.okf.importResult', {
        total: importResult.total,
        created: importResult.created,
        updated: importResult.updated,
        skipped: importResult.skipped,
      }) }}
      <span v-if="importResult.errors?.length" class="error-text">
        {{ importResult.errors.slice(0, 3).join('; ') }}
      </span>
    </p>

    <section class="block">
      <div class="block-header">
        <h4>{{ t('wiki.okf.lintTitle') }}</h4>
        <button class="mc-btn mc-btn--secondary" :disabled="linting" @click="runLint">
          {{ linting ? t('wiki.okf.linting') : t('wiki.okf.runLint') }}
        </button>
      </div>
      <p v-if="!linting && lintIssues.length === 0" class="muted">{{ t('wiki.okf.lintEmpty') }}</p>
      <ul v-else class="issue-list">
        <li v-for="(issue, idx) in lintIssues" :key="idx" class="issue-row">
          <span class="issue-tag" :data-type="issue.issueType">{{ issue.issueType }}</span>
          <span class="issue-title">{{ issue.title || issue.slug }}</span>
          <span class="issue-msg">{{ issue.message }}</span>
        </li>
      </ul>
    </section>

    <section class="block">
      <div class="block-header">
        <h4>{{ t('wiki.okf.searchTitle') }}</h4>
      </div>
      <div class="search-row">
        <input
          v-model="query"
          class="text-input"
          :placeholder="t('wiki.okf.searchPlaceholder')"
          @keyup.enter="runSearch"
        />
        <button class="mc-btn mc-btn--primary" :disabled="searching || !query.trim()" @click="runSearch">
          {{ searching ? t('wiki.okf.searching') : t('wiki.okf.search') }}
        </button>
      </div>
      <div v-if="searchResult" class="concept-grid">
        <div v-for="concept in searchResult.concepts" :key="concept.conceptId" class="concept-card">
          <div class="concept-head">
            <span class="concept-type">{{ concept.type }}</span>
            <span class="concept-title">{{ concept.title }}</span>
          </div>
          <div class="concept-id">{{ concept.conceptId }}</div>
          <p class="concept-desc">{{ concept.description || '—' }}</p>
        </div>
        <p v-if="searchResult.concepts.length === 0" class="muted">{{ t('wiki.okf.searchEmpty') }}</p>
      </div>
      <div v-if="searchResult?.related?.length" class="related-row">
        <span class="muted">{{ t('wiki.okf.related') }}:</span>
        <span v-for="item in searchResult.related" :key="item.conceptId" class="related-chip">
          {{ item.title }}
        </span>
      </div>
    </section>

    <section class="block">
      <div class="block-header">
        <h4>{{ t('wiki.discovery.title') }}</h4>
        <button class="mc-btn mc-btn--secondary" :disabled="scanning" @click="runDiscoveryScan">
          {{ scanning ? t('wiki.discovery.scanning') : t('wiki.discovery.scan') }}
        </button>
      </div>
      <p v-if="suggestions.length === 0" class="muted">{{ t('wiki.discovery.empty') }}</p>
      <ul v-else class="suggestion-list">
        <li v-for="item in suggestions" :key="item.id" class="suggestion-row">
          <div class="suggestion-main">
            <span class="issue-tag" :data-type="item.suggestionType">{{ item.suggestionType }}</span>
            <span class="issue-title">{{ item.title }}</span>
            <span class="issue-msg">{{ item.reason }}</span>
          </div>
          <div class="suggestion-actions" v-if="item.status === 'pending'">
            <button class="mc-btn mc-btn--primary" @click="confirmSuggestion(item)">{{ t('wiki.discovery.confirm') }}</button>
            <button class="mc-btn mc-btn--secondary" @click="rejectSuggestion(item)">{{ t('wiki.discovery.reject') }}</button>
          </div>
          <span v-else class="issue-tag">{{ item.status }}</span>
        </li>
      </ul>
    </section>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { Loading } from '@element-plus/icons-vue'
import { mcToast } from '@/composables/useMcToast'
import { wikiApi } from '@/api/index'
import { useWikiStore } from '@/stores/useWikiStore'

interface OkfLintIssue {
  issueType: string
  conceptId?: string
  slug?: string
  title?: string
  message?: string
}

interface OkfConcept {
  pageId?: string
  conceptId: string
  slug: string
  title: string
  type: string
  description?: string
}

interface OkfSearchResult {
  query: string
  concepts: OkfConcept[]
  related: OkfConcept[]
}

interface DiscoverySuggestion {
  id: string | number
  suggestionType: string
  title: string
  reason?: string
  status: string
}

const { t } = useI18n()
const store = useWikiStore()

const fileInput = ref<HTMLInputElement | null>(null)
const exporting = ref(false)
const importing = ref(false)
const linting = ref(false)
const searching = ref(false)
const scanning = ref(false)
const query = ref('')
const lintIssues = ref<OkfLintIssue[]>([])
const searchResult = ref<OkfSearchResult | null>(null)
const importResult = ref<{ total: number; created: number; updated: number; skipped: number; errors: string[] } | null>(null)
const suggestions = ref<DiscoverySuggestion[]>([])

function kbId(): number | null {
  return store.currentKB?.id ?? null
}

async function loadSuggestions() {
  const id = kbId()
  if (!id) return
  try {
    const resp: any = await wikiApi.listDiscoverySuggestions(id)
    suggestions.value = resp?.data ?? resp ?? []
  } catch {
    suggestions.value = []
  }
}

async function loadLint() {
  const id = kbId()
  if (!id) return
  try {
    const resp: any = await wikiApi.okfLint(id)
    lintIssues.value = resp?.data ?? resp ?? []
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
  }
}

async function onExport() {
  const id = kbId()
  if (!id) return
  exporting.value = true
  try {
    const blob: any = await wikiApi.okfExport(id)
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = `${store.currentKB?.name || 'knowledge-base'}-okf.zip`
    document.body.appendChild(a)
    a.click()
    a.remove()
    URL.revokeObjectURL(url)
  } catch (e: any) {
    mcToast.error(e?.message ?? t('wiki.okf.exportFailed'))
  } finally {
    exporting.value = false
  }
}

function pickFile() {
  fileInput.value?.click()
}

async function onFileChange(event: Event) {
  const input = event.target as HTMLInputElement
  const file = input.files?.[0]
  const id = kbId()
  if (!file || !id) return
  importing.value = true
  importResult.value = null
  try {
    const resp: any = await wikiApi.okfImport(id, file)
    importResult.value = resp?.data ?? resp
    mcToast.success(t('wiki.okf.importDone'))
    await Promise.all([loadLint(), store.fetchPages(id)])
  } catch (e: any) {
    mcToast.error(e?.message ?? t('wiki.okf.importFailed'))
  } finally {
    importing.value = false
    input.value = ''
  }
}

async function runLint() {
  const id = kbId()
  if (!id) return
  linting.value = true
  try {
    await loadLint()
  } finally {
    linting.value = false
  }
}

async function runSearch() {
  const id = kbId()
  if (!id || !query.value.trim()) return
  searching.value = true
  try {
    const resp: any = await wikiApi.okfSearchConcepts(id, query.value.trim(), 8)
    searchResult.value = resp?.data ?? resp
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
  } finally {
    searching.value = false
  }
}

async function runDiscoveryScan() {
  const id = kbId()
  if (!id) return
  scanning.value = true
  try {
    await wikiApi.scanDiscovery(id)
    mcToast.success(t('wiki.discovery.scanQueued'))
    await loadSuggestions()
  } catch (e: any) {
    mcToast.error(e?.message ?? t('wiki.discovery.scanFailed'))
  } finally {
    scanning.value = false
  }
}

async function confirmSuggestion(item: DiscoverySuggestion) {
  const id = kbId()
  if (!id) return
  try {
    await wikiApi.confirmDiscovery(id, item.id)
    item.status = 'confirmed'
    mcToast.success(t('wiki.discovery.confirmed'))
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
  }
}

async function rejectSuggestion(item: DiscoverySuggestion) {
  const id = kbId()
  if (!id) return
  try {
    await wikiApi.rejectDiscovery(id, item.id)
    item.status = 'rejected'
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
  }
}

onMounted(() => {
  loadLint()
  loadSuggestions()
})

watch(() => store.currentKB?.id, () => {
  lintIssues.value = []
  searchResult.value = null
  importResult.value = null
  suggestions.value = []
  loadLint()
  loadSuggestions()
})
</script>

<style scoped>
.okf-panel { display: flex; flex-direction: column; gap: 20px; height: 100%; overflow-y: auto; padding-right: 4px; }
.panel-header { display: flex; justify-content: space-between; gap: 16px; align-items: flex-start; }
.panel-title { font-size: 16px; font-weight: 600; }
.panel-desc { color: var(--el-text-color-secondary); font-size: 12px; margin-top: 4px; }
.header-actions { display: flex; gap: 8px; flex-wrap: wrap; }
.hidden-input { display: none; }
.block { border-top: 1px solid var(--mc-border-light); padding-top: 16px; }
.block-header { display: flex; justify-content: space-between; align-items: center; gap: 8px; margin-bottom: 10px; }
.block-header h4 { font-size: 14px; font-weight: 600; }
.search-row { display: flex; gap: 8px; margin-bottom: 12px; }
.text-input { flex: 1; min-width: 0; border: 1px solid var(--mc-border); border-radius: var(--mc-radius-sm); padding: 7px 10px; font-size: 13px; background: var(--mc-bg-elevated); color: var(--mc-text-primary); }
.text-input:focus-visible { outline: 2px solid var(--mc-primary); outline-offset: 2px; }
.issue-list, .suggestion-list { display: flex; flex-direction: column; gap: 8px; }
.issue-row, .suggestion-row { display: flex; gap: 10px; align-items: center; padding: 8px 10px; border: 1px solid var(--mc-border-light); border-radius: var(--mc-radius-sm); background: var(--mc-bg-muted); }
.issue-tag { font-size: 11px; padding: 2px 6px; border-radius: 4px; background: var(--el-color-warning-light-9); color: var(--el-color-warning); white-space: nowrap; }
.issue-tag[data-type="broken_link"] { background: var(--el-color-danger-light-9); color: var(--el-color-danger); }
.issue-tag[data-type="sop"] { background: var(--el-color-primary-light-9); color: var(--el-color-primary); }
.issue-tag[data-type="tool"] { background: var(--el-color-success-light-9); color: var(--el-color-success); }
.issue-title { font-weight: 500; white-space: nowrap; }
.issue-msg { color: var(--el-text-color-secondary); font-size: 12px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.suggestion-main { display: flex; gap: 10px; align-items: center; flex: 1; min-width: 0; }
.suggestion-actions { display: flex; gap: 6px; }
.concept-grid { display: grid; grid-template-columns: repeat(auto-fill, minmax(240px, 1fr)); gap: 10px; }
.concept-card { border: 1px solid var(--mc-border-light); border-radius: var(--mc-radius-sm); padding: 10px; background: var(--mc-bg-elevated); }
.concept-head { display: flex; gap: 8px; align-items: center; }
.concept-type { font-size: 11px; color: var(--el-color-primary); }
.concept-title { font-weight: 600; }
.concept-id { font-size: 11px; color: var(--el-text-color-placeholder); margin-top: 2px; word-break: break-all; }
.concept-desc { font-size: 12px; color: var(--el-text-color-secondary); margin-top: 6px; }
.related-row { display: flex; gap: 8px; flex-wrap: wrap; align-items: center; margin-top: 10px; }
.related-chip { font-size: 12px; padding: 2px 8px; border-radius: 999px; background: var(--mc-bg-muted); color: var(--mc-text-secondary); }
.result-line { font-size: 12px; color: var(--mc-success); }
.error-text { color: var(--mc-danger); margin-left: 8px; }
.muted { color: var(--mc-text-secondary); font-size: 12px; }

.block-header .mc-btn,
.suggestion-actions .mc-btn,
.search-row .mc-btn {
  min-height: 30px;
  padding: 0 12px;
  font-size: 12px;
}
</style>