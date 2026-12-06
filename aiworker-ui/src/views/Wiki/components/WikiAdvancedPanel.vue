<template>
  <div class="adv-panel">
    <!-- Sub-navigation across the five advanced management surfaces -->
    <div class="adv-subtabs">
      <button
        v-for="s in sections" :key="s.key"
        class="adv-subtab" :class="{ active: section === s.key }"
        @click="switchSection(s.key)"
      >{{ s.label }}</button>
    </div>

    <!-- ===================== REQ-1: PageType Profile ===================== -->
    <!--
      Kept mounted via v-show (not v-if) so the guided form editor preserves
      in-progress edits when the user bounces to another advanced sub-tab and
      back. The editor loads/validates/saves the profile itself.
    -->
    <WikiPageTypeProfileEditor v-show="section === 'profile'" class="adv-section" />

    <!-- ===================== REQ-2: Layers & Stale ===================== -->
    <section v-if="section === 'layers'" class="adv-section">
      <header class="adv-head">
        <div>
          <h3>{{ t('wiki.adv.layers.title') }}</h3>
          <p class="adv-desc">{{ t('wiki.adv.layers.desc') }}</p>
        </div>
        <button class="mc-btn mc-btn--secondary" @click="loadLayers" :disabled="layers.busy">{{ t('common.refresh') }}</button>
      </header>
      <div class="layer-stats">
        <div class="stat-chip"><b>{{ layerGroups.fact.length }}</b> {{ t('wiki.adv.layers.fact') }}</div>
        <div class="stat-chip"><b>{{ layerGroups.experience.length }}</b> {{ t('wiki.adv.layers.experience') }}</div>
        <div class="stat-chip"><b>{{ layerGroups.other.length }}</b> {{ t('wiki.adv.layers.other') }}</div>
        <div class="stat-chip stale"><b>{{ staleCount }}</b> {{ t('wiki.adv.layers.stale') }}</div>
      </div>
      <div v-if="layers.pages.length === 0 && !layers.busy" class="empty-hint">{{ t('wiki.adv.layers.empty') }}</div>
      <div v-else class="table-scroll">
      <table class="adv-table">
        <thead><tr>
          <th>{{ t('wiki.adv.layers.page') }}</th>
          <th>{{ t('wiki.adv.layers.layer') }}</th>
          <th>{{ t('wiki.adv.layers.status') }}</th>
        </tr></thead>
        <tbody>
          <tr v-for="p in layers.pages" :key="p.id" :class="{ 'row-stale': isStale(p) }">
            <td class="cell-title">{{ p.title || p.slug }}</td>
            <td><span class="layer-tag" :class="layerClass(p.knowledgeLayer)">{{ p.knowledgeLayer || '—' }}</span></td>
            <td>
              <span v-if="isStale(p)" class="badge badge-warn" :title="staleReason(p)">{{ t('wiki.adv.layers.staleTag') }}</span>
              <span v-else class="badge badge-ok">{{ t('wiki.adv.layers.fresh') }}</span>
            </td>
          </tr>
        </tbody>
      </table>
      </div>
    </section>

    <!-- ===================== REQ-3: Permissions ===================== -->
    <section v-else-if="section === 'permissions'" class="adv-section">
      <header class="adv-head">
        <div>
          <h3>{{ t('wiki.adv.perm.title') }}</h3>
          <p class="adv-desc">{{ t('wiki.adv.perm.desc') }}</p>
        </div>
      </header>
      <div class="perm-agent-row">
        <label>{{ t('wiki.adv.perm.agent') }}</label>
        <AgentPickerDialog
          v-model="perm.agentId"
          :agents="agents"
          :placeholder="t('wiki.adv.perm.selectAgent')"
          clearable
          @change="loadPermissions"
        />
      </div>
      <template v-if="perm.agentId">
        <div class="table-scroll">
        <table class="adv-table">
          <thead><tr>
            <th>{{ t('wiki.adv.perm.pageType') }}</th>
            <th>R</th><th>C</th><th>U</th><th>D</th>
            <th>{{ t('wiki.adv.perm.policy') }}</th>
            <th></th>
          </tr></thead>
          <tbody>
            <tr v-for="row in perm.rows" :key="row.id">
              <td class="cell-title">{{ row.pageType }}</td>
              <td>{{ flag(row.canRead) }}</td>
              <td>{{ flag(row.canCreate) }}</td>
              <td>{{ flag(row.canUpdate) }}</td>
              <td>{{ flag(row.canDelete) }}</td>
              <td><span class="badge" :class="policyClass(row.writePolicy)">{{ row.writePolicy }}</span></td>
              <td><button class="mc-btn mc-btn--ghost link-danger" @click="deletePermission(row)">{{ t('common.delete') }}</button></td>
            </tr>
            <tr v-if="perm.rows.length === 0"><td colspan="7" class="empty-hint">{{ t('wiki.adv.perm.noRows') }}</td></tr>
          </tbody>
        </table>
        </div>
        <div class="perm-add">
          <input v-model.trim="perm.draft.pageType" class="form-input compact" :placeholder="t('wiki.adv.perm.pageTypeHint')" />
          <label class="ck"><input type="checkbox" v-model="perm.draft.canRead" /> R</label>
          <label class="ck"><input type="checkbox" v-model="perm.draft.canCreate" /> C</label>
          <label class="ck"><input type="checkbox" v-model="perm.draft.canUpdate" /> U</label>
          <label class="ck"><input type="checkbox" v-model="perm.draft.canDelete" /> D</label>
          <select v-model="perm.draft.writePolicy" class="form-input compact">
            <option value="allow">allow</option>
            <option value="approval_required">approval_required</option>
            <option value="deny">deny</option>
          </select>
          <button class="mc-btn mc-btn--primary" @click="savePermission" :disabled="!perm.draft.pageType">{{ t('wiki.adv.perm.addRule') }}</button>
        </div>
      </template>
    </section>

    <!-- Source-watcher moved to the unified Sources tab (RawMaterialPanel). -->

    <!-- ===================== REQ-5: Pipeline ===================== -->
    <section v-else-if="section === 'pipeline'" class="adv-section">
      <header class="adv-head">
        <div>
          <h3>{{ t('wiki.adv.pipeline.title') }}</h3>
          <p class="adv-desc">{{ t('wiki.adv.pipeline.desc') }}</p>
        </div>
        <button class="mc-btn mc-btn--secondary" @click="loadPipelines" :disabled="pipeline.busy">{{ t('common.refresh') }}</button>
      </header>
      <div class="table-scroll">
      <table class="adv-table">
        <thead><tr>
          <th>{{ t('wiki.adv.pipeline.name') }}</th>
          <th>{{ t('wiki.adv.pipeline.trigger') }}</th>
          <th>{{ t('wiki.adv.pipeline.enabled') }}</th>
          <th></th>
        </tr></thead>
        <tbody>
          <tr v-for="d in pipeline.defs" :key="d.id">
            <td class="cell-title">{{ d.name }}</td>
            <td>{{ d.triggerType }}</td>
            <td>{{ d.enabled ? '✓' : '—' }}</td>
            <td class="cell-actions">
              <button class="mc-btn mc-btn--ghost link" @click="viewRuns(d)">{{ t('wiki.adv.pipeline.runs') }}</button>
              <button class="mc-btn mc-btn--ghost link-danger" @click="deletePipeline(d)">{{ t('common.delete') }}</button>
            </td>
          </tr>
          <tr v-if="pipeline.defs.length === 0"><td colspan="4" class="empty-hint">{{ t('wiki.adv.pipeline.empty') }}</td></tr>
        </tbody>
      </table>
      </div>

      <div v-if="pipeline.runsFor" class="runs-box">
        <div class="runs-head">
          <b>{{ t('wiki.adv.pipeline.runsFor', { name: pipeline.runsFor.name }) }}</b>
          <button class="mc-btn mc-btn--ghost link" @click="pipeline.runsFor = null">{{ t('common.close') }}</button>
        </div>
        <div class="table-scroll">
        <table class="adv-table compact">
          <thead><tr><th>#</th><th>{{ t('wiki.adv.pipeline.status') }}</th><th>{{ t('wiki.adv.pipeline.startedAt') }}</th></tr></thead>
          <tbody>
            <tr v-for="r in pipeline.runs" :key="r.id">
              <td>{{ r.id }}</td>
              <td><span class="badge" :class="runClass(r.status)">{{ r.status }}</span></td>
              <td>{{ r.createTime }}</td>
            </tr>
            <tr v-if="pipeline.runs.length === 0"><td colspan="3" class="empty-hint">{{ t('wiki.adv.pipeline.noRuns') }}</td></tr>
          </tbody>
        </table>
        </div>
      </div>

      <label class="field-label">{{ t('wiki.adv.pipeline.editor') }}</label>
      <textarea
        v-model="pipeline.config"
        class="code-editor" spellcheck="false"
        :placeholder="t('wiki.adv.pipeline.editorHint')"
      ></textarea>
      <div v-if="pipeline.issues.length" class="issue-box">
        <div v-for="(iss, i) in pipeline.issues" :key="i" class="issue-line">⚠ {{ iss }}</div>
      </div>
      <div class="adv-actions">
        <button class="mc-btn mc-btn--secondary" @click="validatePipeline" :disabled="pipeline.busy">{{ t('wiki.adv.validate') }}</button>
        <button class="mc-btn mc-btn--primary" @click="savePipeline" :disabled="pipeline.busy">{{ t('wiki.adv.pipeline.saveDef') }}</button>
      </div>
    </section>
  </div>
</template>

<script setup lang="ts">
import { ref, reactive, computed, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { useWikiStore } from '@/stores/useWikiStore'
import { useAgentStore } from '@/stores/useAgentStore'
import { wikiApi } from '@/api/index'
import { mcToast } from '@/composables/useMcToast'
import { mcConfirm } from '@/components/common/useConfirm'
import AgentPickerDialog from '@/components/common/AgentPickerDialog.vue'
import WikiPageTypeProfileEditor from './WikiPageTypeProfileEditor.vue'

const { t } = useI18n()
const store = useWikiStore()
const agentStore = useAgentStore()

// kbId stays a string for its whole lifecycle (Snowflake precision rule).
const kbId = computed(() => (store.currentKB ? String(store.currentKB.id) : ''))
const agents = computed(() => agentStore.agents)

const section = ref<'profile' | 'layers' | 'permissions' | 'pipeline'>('profile')
const sections = computed(() => [
  { key: 'profile' as const, label: t('wiki.adv.profile.tab') },
  { key: 'layers' as const, label: t('wiki.adv.layers.tab') },
  { key: 'permissions' as const, label: t('wiki.adv.perm.tab') },
  { key: 'pipeline' as const, label: t('wiki.adv.pipeline.tab') },
])

const loaded = reactive<Record<string, boolean>>({})
function switchSection(key: typeof section.value) {
  section.value = key
  if (loaded[key]) return
  loaded[key] = true
  if (key === 'layers') loadLayers()
  else if (key === 'permissions') { if (agents.value.length === 0) agentStore.fetchAgents() }
  else if (key === 'pipeline') loadPipelines()
}

function unwrap(res: any) { return res?.data ?? res }
function errMsg(e: any, fallback: string) { return e?.response?.data?.message || fallback }

// ---- REQ-1 Profile lives in WikiPageTypeProfileEditor (guided form + JSON) ----

// ---- REQ-2 Layers & Stale ----
const layers = reactive({ pages: [] as any[], busy: false })
async function loadLayers() {
  if (!kbId.value) return
  layers.busy = true
  try {
    layers.pages = unwrap(await wikiApi.listPages(kbId.value as any)) || []
  } catch (e: any) { mcToast.error(errMsg(e, 'Load pages failed')) } finally { layers.busy = false }
}
function isStale(p: any) { return p.stale === 1 || p.stale === true }
const staleCount = computed(() => layers.pages.filter(isStale).length)
const layerGroups = computed(() => {
  const g = { fact: [] as any[], experience: [] as any[], other: [] as any[] }
  for (const p of layers.pages) {
    if (p.knowledgeLayer === 'fact') g.fact.push(p)
    else if (p.knowledgeLayer === 'experience') g.experience.push(p)
    else g.other.push(p)
  }
  return g
})
function layerClass(l?: string) { return l === 'fact' ? 'tag-fact' : l === 'experience' ? 'tag-exp' : 'tag-other' }
function staleReason(p: any) {
  try { return p.staleReasonJson ? JSON.stringify(JSON.parse(p.staleReasonJson)) : '' } catch { return p.staleReasonJson || '' }
}

// ---- REQ-3 Permissions ----
const perm = reactive({
  agentId: '',
  rows: [] as any[],
  draft: { pageType: '', canRead: true, canCreate: false, canUpdate: false, canDelete: false, writePolicy: 'approval_required' as 'allow' | 'deny' | 'approval_required' },
})
async function loadPermissions() {
  if (!perm.agentId || !kbId.value) { perm.rows = []; return }
  try {
    perm.rows = unwrap(await wikiApi.listPageTypePermissions(kbId.value, perm.agentId)) || []
  } catch (e: any) { mcToast.error(errMsg(e, 'Load permissions failed')) }
}
async function savePermission() {
  if (!perm.draft.pageType) return
  try {
    await wikiApi.savePageTypePermission(kbId.value, perm.agentId, {
      pageType: perm.draft.pageType,
      canRead: perm.draft.canRead ? 1 : 0,
      canCreate: perm.draft.canCreate ? 1 : 0,
      canUpdate: perm.draft.canUpdate ? 1 : 0,
      canDelete: perm.draft.canDelete ? 1 : 0,
      writePolicy: perm.draft.writePolicy,
    })
    mcToast.success(t('common.saved'))
    perm.draft.pageType = ''
    await loadPermissions()
  } catch (e: any) { mcToast.error(errMsg(e, 'Save failed')) }
}
async function deletePermission(row: any) {
  if (!(await mcConfirm({ title: t('common.delete'), message: t('wiki.adv.perm.deleteConfirm', { type: row.pageType }), tone: 'danger' }))) return
  try {
    await wikiApi.deletePageTypePermission(kbId.value, perm.agentId, String(row.id))
    await loadPermissions()
  } catch (e: any) { mcToast.error(errMsg(e, 'Delete failed')) }
}
function flag(v: any) { return v ? '✓' : '·' }
function policyClass(p?: string) { return p === 'allow' ? 'badge-ok' : p === 'deny' ? 'badge-warn' : 'badge-muted' }

// REQ-4 Source-watcher moved to the unified Sources tab (RawMaterialPanel).

// ---- REQ-5 Pipeline ----
const pipeline = reactive({ defs: [] as any[], config: '', issues: [] as string[], runsFor: null as any, runs: [] as any[], busy: false })
async function loadPipelines() {
  if (!kbId.value) return
  pipeline.busy = true
  try {
    pipeline.defs = unwrap(await wikiApi.listPipelines(kbId.value)) || []
  } catch (e: any) { mcToast.error(errMsg(e, 'Load pipelines failed')) } finally { pipeline.busy = false }
}
async function validatePipeline() {
  pipeline.busy = true
  try {
    const d = unwrap(await wikiApi.validatePipeline(kbId.value, pipeline.config))
    pipeline.issues = d.issues || []
    if (d.valid) mcToast.success(t('wiki.adv.validOk'))
  } catch (e: any) { mcToast.error(errMsg(e, 'Validate failed')) } finally { pipeline.busy = false }
}
async function savePipeline() {
  pipeline.busy = true
  try {
    await wikiApi.savePipeline(kbId.value, pipeline.config)
    mcToast.success(t('common.saved'))
    pipeline.issues = []
    await loadPipelines()
  } catch (e: any) { mcToast.error(errMsg(e, 'Save failed')) } finally { pipeline.busy = false }
}
async function deletePipeline(d: any) {
  if (!(await mcConfirm({ title: t('common.delete'), message: t('wiki.adv.pipeline.deleteConfirm', { name: d.name }), tone: 'danger' }))) return
  try {
    await wikiApi.deletePipeline(kbId.value, String(d.id))
    if (pipeline.runsFor && String(pipeline.runsFor.id) === String(d.id)) pipeline.runsFor = null
    await loadPipelines()
  } catch (e: any) { mcToast.error(errMsg(e, 'Delete failed')) }
}
async function viewRuns(d: any) {
  pipeline.runsFor = d
  try {
    pipeline.runs = unwrap(await wikiApi.listPipelineRuns(kbId.value, String(d.id))) || []
  } catch (e: any) { mcToast.error(errMsg(e, 'Load runs failed')) }
}
function runClass(s?: string) {
  if (s === 'succeeded' || s === 'success') return 'badge-ok'
  if (s === 'failed' || s === 'error') return 'badge-warn'
  return 'badge-muted'
}

onMounted(() => { loaded.profile = true })
</script>

<style scoped>
.adv-panel { display: flex; flex-direction: column; gap: 14px; height: 100%; min-width: 0; }
.adv-subtabs { display: inline-flex; gap: 4px; padding: 4px; background: var(--mc-bg-muted); border-radius: var(--mc-radius-lg); border: 1px solid var(--mc-border-light); align-self: flex-start; flex-wrap: wrap; max-width: 100%; }
.adv-subtab { padding: 6px 13px; border: none; background: none; cursor: pointer; font-size: 13px; color: var(--mc-text-secondary); border-radius: var(--mc-radius-sm); font-weight: 500; transition: background 0.15s ease, color 0.15s ease; }
.adv-subtab:hover { color: var(--mc-text-primary); }
.adv-subtab:focus-visible { outline: 2px solid var(--mc-primary); outline-offset: 2px; }
.adv-subtab.active { color: var(--mc-primary); background: var(--mc-card-bg); font-weight: 600; }

.adv-section { display: flex; flex-direction: column; gap: 12px; overflow-y: auto; padding-right: 2px; min-width: 0; }
.adv-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.adv-head h3 { margin: 0; font-size: 15px; font-weight: 700; color: var(--mc-text-primary); }
.adv-desc { margin: 4px 0 0; font-size: 12px; color: var(--mc-text-tertiary); line-height: 1.5; }

.code-editor { width: 100%; min-height: 240px; font-family: var(--mc-font-mono, ui-monospace, SFMono-Regular, Menlo, monospace); font-size: 12.5px; line-height: 1.6; padding: 12px; border: 1px solid var(--mc-border); border-radius: var(--mc-radius-lg); background: var(--mc-bg-muted); color: var(--mc-text-primary); resize: vertical; outline: none; box-sizing: border-box; }
.code-editor:focus-visible { outline: 2px solid var(--mc-primary); outline-offset: 2px; }

.adv-actions { display: flex; gap: 10px; justify-content: flex-end; flex-wrap: wrap; }

.badge { display: inline-block; padding: 2px 9px; border-radius: 999px; font-size: 11px; font-weight: 600; }
.badge-ok { background: var(--mc-success-bg); color: var(--mc-success); }
.badge-warn { background: var(--mc-warning-bg); color: var(--mc-warning); }
.badge-muted { background: var(--mc-bg-muted); color: var(--mc-text-secondary); }

.issue-box { border: 1px solid var(--mc-danger-border); background: var(--mc-danger-bg); border-radius: var(--mc-radius-sm); padding: 10px 12px; font-size: 12px; color: var(--mc-danger); }
.issue-box.ok { border-color: var(--mc-success); background: var(--mc-success-bg); color: var(--mc-success); }
.issue-line { line-height: 1.6; }

.table-scroll { width: 100%; min-width: 0; overflow-x: auto; }
.adv-table { width: 100%; min-width: 480px; border-collapse: collapse; font-size: 13px; }
.adv-table th { text-align: left; padding: 8px 10px; color: var(--mc-text-tertiary); font-weight: 600; font-size: 11px; text-transform: uppercase; letter-spacing: 0.03em; border-bottom: 1px solid var(--mc-border-light); }
.adv-table td { padding: 8px 10px; border-bottom: 1px solid var(--mc-border-light); color: var(--mc-text-primary); }
.adv-table.compact td, .adv-table.compact th { padding: 6px 10px; }
.cell-title { font-weight: 600; }
.cell-actions { display: flex; gap: 12px; }
.row-stale { background: var(--mc-warning-bg); }

.layer-tag { padding: 2px 8px; border-radius: 6px; font-size: 11px; font-weight: 600; }
.tag-fact { background: var(--mc-primary-bg); color: var(--mc-primary); }
.tag-exp { background: var(--mc-success-bg); color: var(--mc-success); }
.tag-other { background: var(--mc-bg-muted); color: var(--mc-text-secondary); }

.layer-stats { display: flex; gap: 10px; flex-wrap: wrap; }
.stat-chip { padding: 8px 14px; background: var(--mc-bg-muted); border-radius: var(--mc-radius-sm); font-size: 12px; color: var(--mc-text-secondary); }
.stat-chip b { font-size: 16px; color: var(--mc-text-primary); margin-right: 4px; }
.stat-chip.stale b { color: var(--mc-warning); }

.perm-agent-row { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.perm-agent-row label, .field-label { font-size: 12px; font-weight: 600; color: var(--mc-text-secondary); }
.perm-add { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; padding-top: 8px; }
.ck { display: inline-flex; align-items: center; gap: 4px; font-size: 12px; color: var(--mc-text-secondary); }

.form-input { padding: 8px 12px; border: 1px solid var(--mc-border); border-radius: var(--mc-radius-sm); font-size: 13px; background: var(--mc-bg-elevated); color: var(--mc-text-primary); outline: none; box-sizing: border-box; }
.form-input:focus-visible { outline: 2px solid var(--mc-primary); outline-offset: 2px; }
.form-input.compact { padding: 6px 10px; }

.link,
.link-danger { min-height: 24px; padding: 0 6px; font-size: 12px; color: var(--mc-primary); }
.link-danger { color: var(--mc-danger); }
.empty-hint { color: var(--mc-text-tertiary); font-size: 13px; text-align: center; padding: 18px; }

.kv-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(160px, 1fr)); gap: 10px; }
.kv { display: flex; flex-direction: column; gap: 3px; padding: 10px 12px; background: var(--mc-bg-muted); border-radius: var(--mc-radius-sm); }
.kv span { font-size: 11px; color: var(--mc-text-tertiary); }
.kv b { font-size: 14px; color: var(--mc-text-primary); }
.dir-row { display: flex; gap: 8px; flex-wrap: wrap; }
.dir-row .form-input { flex: 1; min-width: 0; }
.dir-editor { min-height: 100px; font-size: 12.5px; }

.runs-box { border: 1px solid var(--mc-border-light); border-radius: var(--mc-radius-lg); padding: 12px; background: var(--mc-bg-muted); }
.runs-head { display: flex; justify-content: space-between; align-items: center; gap: 8px; margin-bottom: 8px; }
</style>
