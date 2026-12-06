<template>
  <div class="mc-page-shell">
    <div class="mc-page-frame">
      <div class="mc-page-inner sop-page">
    <McPageHeader :title="t('sop.title')" :description="t('sop.desc')">
      <template #meta>
        <span class="page-meta-chip">{{ t('sop.defined', { count: items.length }) }}</span>
      </template>
      <template #actions>
        <button class="mc-btn mc-btn--secondary" @click="openGenerate">{{ t('sop.aiGenerate') }}</button>
        <button class="mc-btn mc-btn--primary" @click="newSop">{{ t('sop.new') }}</button>
        <button class="mc-btn mc-btn--secondary btn-help" :aria-label="t('sop.help')" :title="t('sop.help')" @click="openHelp">
          <span aria-hidden="true">?</span>
        </button>
      </template>
    </McPageHeader>

    <section v-if="selected" class="sop-context-toolbar" :aria-label="t('sop.title')">
      <div class="context-identity">
        <span class="context-dot" aria-hidden="true"></span>
        <strong>{{ form.name || selected.name }}</strong>
      </div>
      <div class="context-actions">
        <button class="mc-btn mc-btn--secondary" @click="openRewrite">{{ t('sop.aiRewrite') }}</button>
        <button class="mc-btn mc-btn--secondary" @click="duplicateSelected">{{ t('sop.duplicate') }}</button>
        <button class="mc-btn mc-btn--secondary" :disabled="!selected" @click="toggleBranches">{{ t('sop.branches') }}</button>
        <button class="mc-btn mc-btn--secondary" :disabled="!selected" @click="toggleRevisions">{{ t('sop.revisions') }}</button>
        <button class="mc-btn mc-btn--secondary" :disabled="!selected" @click="refresh">{{ t('common.refresh', 'Refresh') }}</button>
      </div>
    </section>

      <div v-if="helpOpen" class="help-overlay" @click.self="helpOpen = false" @keydown="onHelpKeydown">
        <div class="help-dialog" role="dialog" aria-modal="true" aria-labelledby="sop-help-title" tabindex="-1" ref="helpDialog">
          <div class="help-dialog__header">
            <span id="sop-help-title" class="help-dialog__title">{{ t('sop.helpTitle') }}</span>
            <button class="mc-btn mc-btn--secondary" @click="helpOpen = false" :aria-label="t('sop.close')">{{ t('sop.close') }}</button>
          </div>
          <div v-if="helpLoading" class="help-dialog__body muted" role="status">{{ t('common.loading') }}</div>
          <div v-else class="help-dialog__body markdown-body" v-html="helpHtml"></div>
        </div>
      </div>

    <div v-if="generateOpen" class="generate-panel">
      <div class="column-title">{{ t('sop.generateTitle') }}</div>
      <input v-model="generateForm.name" class="text-input" :placeholder="t('sop.namePlaceholder')" />
      <textarea v-model="generateForm.description" class="generate-input" :placeholder="t('sop.generateDescPlaceholder')" />
      <textarea v-model="generateForm.content" class="generate-input generate-input--short" :placeholder="t('sop.generateContentPlaceholder')" />
      <div class="editor-actions">
        <button class="mc-btn mc-btn--primary" :disabled="generating || !generateForm.description.trim()" @click="runGenerate">
          {{ generating ? t('sop.generating') : t('sop.generate') }}
        </button>
        <button class="mc-btn mc-btn--secondary" @click="generateOpen = false">{{ t('common.cancel', 'Cancel') }}</button>
      </div>
      <ul v-if="generateWarnings.length" class="issue-list warning">
        <li v-for="(warn, idx) in generateWarnings" :key="'g' + idx">{{ warn }}</li>
      </ul>
    </div>

    <div v-if="rewriteOpen" class="generate-panel">
      <div class="column-title">{{ t('sop.rewriteTitle') }}</div>
      <textarea v-model="rewriteInstruction" class="generate-input" :placeholder="t('sop.rewritePlaceholder')" />
      <div class="editor-actions">
        <button class="mc-btn mc-btn--primary" :disabled="rewriting || !rewriteInstruction.trim()" @click="runRewrite">
          {{ rewriting ? t('sop.rewriting') : t('sop.rewrite') }}
        </button>
        <button class="mc-btn mc-btn--secondary" @click="rewriteOpen = false">{{ t('common.cancel', 'Cancel') }}</button>
      </div>
      <ul v-if="generateWarnings.length" class="issue-list warning">
        <li v-for="(warn, idx) in generateWarnings" :key="'rw' + idx">{{ warn }}</li>
      </ul>
    </div>

    <div class="sop-layout">
      <aside class="sop-list" :aria-label="t('sop.title')">
        <div class="list-heading">
          <h2 class="panel-title">{{ t('sop.title') }}</h2>
          <button class="mc-btn mc-btn--secondary list-refresh" :disabled="loading" @click="refresh">{{ t('common.refresh', 'Refresh') }}</button>
        </div>
        <div v-if="loading" class="list-state" role="status">
          <span class="loading-mark" aria-hidden="true"></span>
          <p>{{ t('common.loading') }}</p>
        </div>
        <div v-else-if="listError" class="list-state list-state--error" role="alert">
          <p class="state-title">{{ t('sop.listFailed') }}</p>
          <p class="state-detail">{{ listError }}</p>
          <button class="mc-btn mc-btn--secondary" @click="refresh">{{ t('common.refresh', 'Refresh') }}</button>
        </div>
        <div v-else-if="items.length === 0" class="list-state">
          <p class="state-title">{{ t('sop.empty') }}</p>
          <button class="mc-btn mc-btn--primary" @click="newSop">{{ t('sop.new') }}</button>
        </div>
        <div v-else class="sop-list-items">
          <button
            v-for="item in items"
            :key="item.id"
            type="button"
            class="sop-item"
            :class="{ active: selectedId === item.id }"
            :aria-pressed="selectedId === item.id"
            :aria-current="selectedId === item.id ? 'true' : undefined"
            @click="select(item)"
          >
            <span class="sop-item-title">{{ item.name }}</span>
            <span class="sop-item-meta">
              <span class="status-tag" :data-status="item.status">{{ item.status }}</span>
              <span>v{{ item.version }}</span>
            </span>
          </button>
        </div>
      </aside>

      <section class="sop-editor">
        <div class="form-row">
          <label for="sop-name">{{ t('sop.name') }}</label>
          <input id="sop-name" v-model="form.name" class="text-input" :placeholder="t('sop.namePlaceholder')" />
        </div>
        <div class="form-row">
          <label for="sop-description">{{ t('sop.description') }}</label>
          <input id="sop-description" v-model="form.description" class="text-input" :placeholder="t('sop.descriptionPlaceholder')" />
        </div>
        <div class="form-row">
          <label for="sop-triggers">{{ t('sop.triggers') }}</label>
          <input id="sop-triggers" v-model="form.triggersText" class="text-input" :placeholder="t('sop.triggersPlaceholder')" />
        </div>

        <div class="sop-meta-bar">
          <span class="meta-chip" :data-status="selectedBranch ? 'branch' : (selected?.status || 'draft')">
            {{ selectedBranch ? t('sop.branchBadge') : (selected?.status || 'draft') }}
          </span>
          <span class="meta-chip">v{{ selectedBranch?.headVersion || selected?.version || '1.0.0' }}</span>
          <span class="meta-chip">{{ (parsedGraph.nodes ?? []).length }} {{ t('sop.nodes') }}</span>
          <span class="meta-chip">{{ (parsedGraph.edges ?? []).length }} {{ t('sop.edges') }}</span>
          <span v-if="selectedBranch" class="meta-chip meta-chip--hint">
            {{ t('sop.branchHint') }}
          </span>
        </div>

        <div class="editor-grid">
          <div class="editor-column">
            <div class="column-title">{{ t('sop.graphJson') }}</div>
            <textarea id="sop-graph-json" v-model="form.graphText" class="graph-input" spellcheck="false" :aria-label="t('sop.graphJson')" />
            <div class="editor-actions">
              <button class="mc-btn mc-btn--secondary" :disabled="saving" @click="validateGraph">{{ t('sop.validate') }}</button>
              <button class="mc-btn mc-btn--primary" :disabled="saving || !form.name.trim()" @click="save">
                {{ saving ? t('sop.saving') : t('sop.save') }}
              </button>
              <button class="mc-btn mc-btn--secondary" :disabled="!selected || selected.status === 'published'" @click="publish">
                {{ t('sop.publish') }}
              </button>
              <button class="mc-btn mc-btn--secondary" :disabled="!selected" @click="archive">{{ t('sop.archive') }}</button>
              <button class="mc-btn mc-btn--danger" :disabled="!selected" @click="remove">{{ t('sop.delete') }}</button>
            </div>
            <div v-if="validation" class="validation" :class="{ invalid: !validation.valid }" :role="validation.valid ? 'status' : 'alert'">
              <div v-if="validation.valid" class="valid-line">{{ t('sop.valid') }}</div>
              <ul v-if="validation.errors?.length" class="issue-list">
                <li v-for="(error, idx) in validation.errors" :key="'e' + idx">{{ error }}</li>
              </ul>
              <ul v-if="validation.warnings?.length" class="issue-list warning">
                <li v-for="(warn, idx) in validation.warnings" :key="'w' + idx">{{ warn }}</li>
              </ul>
            </div>
          </div>

          <div class="editor-column">
            <div class="column-title">{{ t('sop.preview') }}</div>
            <div class="flow-wrap">
              <VueFlow
                :nodes="flowNodes"
                :edges="flowEdges"
                :min-zoom="0.2"
                :max-zoom="1.6"
                fit-view-on-init
                class="sop-flow"
              >
                <Background />
                <Controls />
              </VueFlow>
            </div>
          </div>
        </div>

        </section>
    </div>

    <section v-if="trayOpen" class="sop-tray" :style="{ height: trayHeight + 'px' }">
      <div class="sop-tray__resizer" role="separator" aria-orientation="vertical" :aria-valuenow="trayHeight" aria-valuemin="180" :aria-valuemax="maxTrayHeight" :title="t('sop.resizeTray')" tabindex="0" @mousedown="startTrayResize" @keydown="onTrayResizeKeydown"></div>
      <div class="sop-tray__header">
        <span class="sop-tray__title">
          {{ trayTab === 'branches' ? t('sop.branches') : t('sop.revisions') }}
        </span>
        <div class="sop-tray__actions">
          <template v-if="trayTab === 'branches'">
            <select v-model="branchAgentId" class="text-input tray-select">
              <option value="">{{ t('sop.selectAgent') }}</option>
              <option v-for="agent in agents" :key="agent.id" :value="agent.id">
                {{ agent.name }}
              </option>
            </select>
            <button class="mc-btn mc-btn--secondary" :disabled="!branchAgentId" @click="createBranch">
              {{ t('sop.createBranch') }}
            </button>
            <button class="mc-btn mc-btn--secondary" :disabled="!selectedBranch" @click="syncBranch">
              {{ t('sop.syncBranch') }}
            </button>
            <button class="mc-btn mc-btn--secondary" :disabled="!selectedBranch" @click="promoteBranch">
              {{ t('sop.promoteBranch') }}
            </button>
            <button class="mc-btn mc-btn--secondary" v-if="selectedBranch" @click="clearBranch">
              {{ t('sop.backToMaster') }}
            </button>
          </template>
          <button class="mc-btn mc-btn--secondary" @click="trayOpen = false">{{ t('sop.collapse') }}</button>
        </div>
      </div>
      <div class="sop-tray__body">
        <div class="sop-tray__inner">
          <template v-if="trayTab === 'branches'">
            <p v-if="branches.length === 0" class="muted">{{ t('sop.noBranches') }}</p>
            <table v-else class="tray-table">
              <thead>
                <tr>
                  <th>{{ t('sop.branchAgent') }}</th>
                  <th>{{ t('sop.branchHead') }}</th>
                  <th>{{ t('sop.branchBase') }}</th>
                  <th>{{ t('sop.branchSync') }}</th>
                  <th>{{ t('sop.branchStatus') }}</th>
                  <th>{{ t('sop.branchActions') }}</th>
                </tr>
              </thead>
              <tbody>
                <tr
                  v-for="b in branches"
                  :key="b.id"
                  :class="{ active: selectedBranchId === b.id }"
                >
                  <td class="cell-strong">{{ agentName(b.agentId) }}</td>
                  <td>v{{ b.headVersion }}</td>
                  <td>v{{ b.baseVersion }}</td>
                  <td><span class="status-tag" :data-status="b.syncState">{{ b.syncState }}</span></td>
                  <td>{{ b.status }}</td>
                  <td class="cell-actions">
                    <button class="mc-btn mc-btn--secondary" @click="editBranch(b)">{{ t('sop.branchOpen') }}</button>
                  </td>
                </tr>
              </tbody>
            </table>
          </template>
          <template v-else>
            <p v-if="revisions.length === 0" class="muted">{{ t('sop.noRevisions') }}</p>
            <table v-else class="tray-table">
              <thead>
                <tr>
                  <th>{{ t('sop.revVersion') }}</th>
                  <th>{{ t('sop.revStatus') }}</th>
                  <th>{{ t('sop.revNote') }}</th>
                  <th>{{ t('sop.revTime') }}</th>
                  <th>{{ t('sop.revActions') }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="rev in revisions" :key="rev.id">
                  <td class="cell-strong">v{{ rev.version }}</td>
                  <td><span class="status-tag" :data-status="rev.status">{{ rev.status }}</span></td>
                  <td>{{ rev.note || '—' }}</td>
                  <td>{{ rev.createTime }}</td>
                  <td class="cell-actions">
                    <button class="mc-btn mc-btn--secondary" @click="rollback(rev.version)">{{ t('sop.rollback') }}</button>
                  </td>
                </tr>
              </tbody>
            </table>
          </template>
        </div>
      </div>
    </section>

    <footer class="sop-dock">
      <button
        class="dock-tab"
        :class="{ active: trayOpen && trayTab === 'branches' }"
        :aria-pressed="trayOpen && trayTab === 'branches'"
        @click="openTray('branches')"
      >
        {{ t('sop.branches') }}
      </button>
      <button
        class="dock-tab"
        :class="{ active: trayOpen && trayTab === 'revisions' }"
        :aria-pressed="trayOpen && trayTab === 'revisions'"
        @click="openTray('revisions')"
      >
        {{ t('sop.revisions') }}
      </button>
      <span class="dock-hint">{{ t('sop.dockHint') }}</span>
      <button v-if="trayOpen" class="dock-close" @click="trayOpen = false">{{ t('sop.collapse') }}</button>
    </footer>
  </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, onBeforeUnmount, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import McPageHeader from '@/components/common/McPageHeader.vue'
import { Background } from '@vue-flow/background'
import { Controls } from '@vue-flow/controls'
import { VueFlow, type Edge, type Node } from '@vue-flow/core'
import '@vue-flow/core/dist/style.css'
import '@vue-flow/core/dist/theme-default.css'
import { mcToast } from '@/composables/useMcToast'
import { useMarkdownRenderer } from '@/composables/useMarkdownRenderer'
import { agentApi, sopApi } from '@/api/index'

interface SopItem {
  id: string
  name: string
  description?: string
  version: string
  status: string
  agentId?: string | number | null
  graphJson: string
  triggerIntentsJson?: string
}

interface SopNodeDef {
  nodeId?: string
  name?: string
  type?: string
  instruction?: string
  expectedInfo?: string[]
  allowedActions?: string[]
  allowedTools?: string[]
}

interface SopEdgeDef {
  from?: string
  to?: string
  condition?: string
}

interface SopGraphDef {
  startNodeId?: string
  terminalNodeIds?: string[]
  nodes?: SopNodeDef[]
  edges?: SopEdgeDef[]
}

const DEFAULT_GRAPH: SopGraphDef = {
  startNodeId: 'collect',
  terminalNodeIds: ['done'],
  nodes: [
    {
      nodeId: 'collect',
      type: 'collect_info',
      name: '收集信息',
      instruction: '向用户收集办理所需信息',
      expectedInfo: [],
      allowedActions: ['ask_user', 'advance'],
      allowedTools: [],
    },
    {
      nodeId: 'done',
      type: 'terminal',
      name: '完成',
      instruction: '向用户反馈办理结果',
      allowedActions: ['reply'],
      allowedTools: [],
    },
  ],
  edges: [{ from: 'collect', to: 'done', condition: '信息齐全' }],
}

const { t } = useI18n()
const items = ref<SopItem[]>([])
const selectedId = ref<string | null>(null)
const selected = computed(() => items.value.find((item) => item.id === selectedId.value) ?? null)
const loading = ref(false)
const listError = ref('')
const saving = ref(false)
const validation = ref<{ valid: boolean; errors: string[]; warnings: string[] } | null>(null)

interface SopRevision {
  id: string
  version: string
  status: string
  note?: string
  createTime?: string
}

const generateOpen = ref(false)
const generating = ref(false)
const generateWarnings = ref<string[]>([])
const generateForm = reactive({ name: '', description: '', content: '' })
const trayOpen = ref(false)
const trayTab = ref<'branches' | 'revisions'>('branches')
const trayHeight = ref(300)
const maxTrayHeight = computed(() => Math.max(240, window.innerHeight * 0.65))

function onTrayResizeKeydown(event: KeyboardEvent) {
  if (event.key !== 'ArrowUp' && event.key !== 'ArrowDown') return
  event.preventDefault()
  const delta = event.key === 'ArrowUp' ? 16 : -16
  trayHeight.value = Math.min(Math.max(trayHeight.value + delta, 180), maxTrayHeight.value)
}

function startTrayResize(event: MouseEvent) {
  event.preventDefault()
  const startY = event.clientY
  const startHeight = trayHeight.value
  const onMove = (moveEvent: MouseEvent) => {
    const next = startHeight + (startY - moveEvent.clientY)
    const max = maxTrayHeight.value
    trayHeight.value = Math.min(Math.max(next, 180), max)
  }
  const onUp = () => {
    window.removeEventListener('mousemove', onMove)
    window.removeEventListener('mouseup', onUp)
  }
  window.addEventListener('mousemove', onMove)
  window.addEventListener('mouseup', onUp)
}
const showRevisions = computed(() => trayOpen.value && trayTab.value === 'revisions')
const revisions = ref<SopRevision[]>([])
const rewriteOpen = ref(false)
const rewriting = ref(false)
const rewriteInstruction = ref('')

interface SopAgent {
  id: string
  name: string
}

interface SopBranch {
  id: string
  agentId: string
  sopId: string
  name: string
  description?: string
  headVersion: string
  baseVersion: string
  syncState: string
  status: string
  graphJson: string
  triggerIntentsJson?: string
}

const helpOpen = ref(false)
const helpDialog = ref<HTMLElement | null>(null)
let helpReturnFocus: HTMLElement | null = null
const helpLoading = ref(false)
const helpMarkdown = ref('')
const { renderMarkdown } = useMarkdownRenderer()
const helpHtml = computed(() => renderMarkdown(helpMarkdown.value, { wikilink: 'none' }))

async function openHelp() {
  helpReturnFocus = document.activeElement as HTMLElement | null
  helpOpen.value = true
  await nextTick()
  helpDialog.value?.focus()
  if (helpMarkdown.value) return
  helpLoading.value = true
  try {
    const res = await fetch(`${import.meta.env.BASE_URL}help/sop-guide.md`, { cache: 'no-cache' })
    if (!res.ok) throw new Error(`HTTP ${res.status}`)
    helpMarkdown.value = await res.text()
  } catch (e: any) {
    helpMarkdown.value = `# ${t('sop.helpTitle')}\n\n${t('sop.helpLoadFailed')}\n\n\`${e?.message ?? e}\``
  } finally {
    helpLoading.value = false
  }
}

const branches = ref<SopBranch[]>([])
const agents = ref<SopAgent[]>([])
const branchAgentId = ref('')
const selectedBranchId = ref<string | null>(null)
const selectedBranch = computed(
  () => branches.value.find((branch) => branch.id === selectedBranchId.value) ?? null,
)

const form = reactive({
  name: '',
  description: '',
  triggersText: '',
  graphText: JSON.stringify(DEFAULT_GRAPH, null, 2),
})

const parsedGraph = computed<SopGraphDef>(() => {
  try {
    return JSON.parse(form.graphText || '{}')
  } catch {
    return {}
  }
})

const flowNodes = computed<Node[]>(() => {
  const nodes = parsedGraph.value.nodes ?? []
  return nodes.map((node, index) => ({
    id: node.nodeId || `node-${index}`,
    label: `${node.name || node.nodeId || 'node'}\n${node.type || ''}`,
    position: { x: (index % 4) * 240, y: Math.floor(index / 4) * 140 },
    class: parsedGraph.value.startNodeId === node.nodeId ? 'sop-node-start' : '',
  }))
})

const flowEdges = computed<Edge[]>(() => {
  return (parsedGraph.value.edges ?? []).map((edge, index) => ({
    id: `edge-${index}`,
    source: edge.from || '',
    target: edge.to || '',
    label: edge.condition || '',
    animated: false,
  })).filter((edge) => edge.source && edge.target)
})

function onHelpKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape') {
    event.stopPropagation()
    helpOpen.value = false
  }
}

window.addEventListener('keydown', onHelpKeydown)
onBeforeUnmount(() => window.removeEventListener('keydown', onHelpKeydown))
watch(helpOpen, (open) => {
  if (!open) helpReturnFocus?.focus()
})

async function loadList() {
  loading.value = true
  listError.value = ''
  try {
    const resp: any = await sopApi.list()
    items.value = resp?.data ?? resp ?? []
    if (!selectedId.value && items.value.length > 0) {
      select(items.value[0])
    }
  } catch (e: any) {
    listError.value = e?.message ?? String(e)
    mcToast.error(listError.value)
  } finally {
    loading.value = false
  }
}

function select(item: SopItem) {
  selectedId.value = item.id
  selectedBranchId.value = null
  validation.value = null
  form.name = item.name || ''
  form.description = item.description || ''
  form.triggersText = parseTriggers(item.triggerIntentsJson).join(', ')
  try {
    form.graphText = JSON.stringify(JSON.parse(item.graphJson || '{}'), null, 2)
  } catch {
    form.graphText = item.graphJson || '{}'
  }
  if (showRevisions.value) loadRevisions()
}

function newSop() {
  selectedId.value = null
  selectedBranchId.value = null
  validation.value = null
  form.name = ''
  form.description = ''
  form.triggersText = ''
  form.graphText = JSON.stringify(DEFAULT_GRAPH, null, 2)
}

function openGenerate() {
  generateOpen.value = true
  generateWarnings.value = []
  generateForm.name = form.name
  generateForm.description = form.description
  generateForm.content = ''
}

async function runGenerate() {
  if (!generateForm.description.trim()) return
  if (selectedId.value && !window.confirm(t('sop.generateOverwrite'))) return
  generating.value = true
  generateWarnings.value = []
  try {
    const resp: any = await sopApi.generate({
      name: generateForm.name.trim() || undefined,
      description: generateForm.description.trim(),
      content: generateForm.content.trim() || undefined,
    })
    const draft = resp?.data ?? resp
    form.name = draft.name || generateForm.name || form.name
    form.description = draft.description || generateForm.description
    form.graphText = JSON.stringify(draft.graph ?? DEFAULT_GRAPH, null, 2)
    form.triggersText = (draft.triggerIntents ?? []).join(', ')
    validation.value = draft.validation ?? null
    generateWarnings.value = draft.warnings ?? []
    generateOpen.value = false
    mcToast[draft.fallback ? 'warning' : 'success'](
      draft.fallback ? t('sop.generateFallback') : t('sop.generateDone'),
    )
  } catch (e: any) {
    mcToast.error(e?.message ?? t('sop.generateFailed'))
  } finally {
    generating.value = false
  }
}

function openRewrite() {
  rewriteOpen.value = true
  rewriteInstruction.value = ''
  generateWarnings.value = []
}

async function runRewrite() {
  if (!selectedId.value || !rewriteInstruction.value.trim()) return
  rewriting.value = true
  generateWarnings.value = []
  try {
    const resp: any = await sopApi.rewrite(selectedId.value, rewriteInstruction.value.trim())
    const draft = resp?.data ?? resp
    form.name = draft.name || form.name
    form.description = draft.description || form.description
    form.graphText = JSON.stringify(draft.graph ?? parsedGraph.value, null, 2)
    form.triggersText = (draft.triggerIntents ?? []).join(', ')
    validation.value = draft.validation ?? null
    generateWarnings.value = draft.warnings ?? []
    rewriteOpen.value = false
    mcToast[draft.fallback ? 'warning' : 'success'](
      draft.fallback ? t('sop.rewriteFallback') : t('sop.rewriteDone'),
    )
  } catch (e: any) {
    mcToast.error(e?.message ?? t('sop.rewriteFailed'))
  } finally {
    rewriting.value = false
  }
}

async function loadAgents() {
  if (agents.value.length > 0) return
  try {
    const resp: any = await agentApi.list({ enabled: true })
    agents.value = resp?.data ?? resp ?? []
  } catch {
    agents.value = []
  }
}

async function openTray(tab: 'branches' | 'revisions') {
  trayOpen.value = true
  trayTab.value = tab
  if (tab === 'branches') {
    await Promise.all([loadAgents(), loadBranches()])
  } else {
    await loadRevisions()
  }
}

async function toggleBranches() {
  await openTray('branches')
}

async function loadBranches() {
  if (!selectedId.value) return
  try {
    const resp: any = await sopApi.branches(selectedId.value)
    branches.value = resp?.data ?? resp ?? []
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
  }
}

async function createBranch() {
  if (!selectedId.value || !branchAgentId.value) return
  try {
    const resp: any = await sopApi.createBranch(selectedId.value, branchAgentId.value)
    const branch: SopBranch = resp?.data ?? resp
    await loadBranches()
    editBranch(branch)
    mcToast.success(t('sop.branchCreated'))
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
  }
}

function editBranch(branch: SopBranch) {
  selectedBranchId.value = branch.id
  validation.value = null
  form.name = branch.name || ''
  form.description = branch.description || ''
  form.triggersText = parseTriggers(branch.triggerIntentsJson).join(', ')
  try {
    form.graphText = JSON.stringify(JSON.parse(branch.graphJson || '{}'), null, 2)
  } catch {
    form.graphText = branch.graphJson || '{}'
  }
  if (showRevisions.value) loadRevisions()
}

function clearBranch() {
  selectedBranchId.value = null
  const master = items.value.find((item) => item.id === selectedId.value)
  if (master) select(master)
}

async function syncBranch() {
  if (!selectedBranchId.value) return
  try {
    const resp: any = await sopApi.syncBranch(selectedBranchId.value)
    const branch: SopBranch = resp?.data ?? resp
    await loadBranches()
    editBranch(branch)
    mcToast.success(t('sop.branchSynced'))
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
  }
}

async function promoteBranch() {
  if (!selectedBranchId.value) return
  try {
    await sopApi.promoteBranch(selectedBranchId.value)
    await Promise.all([loadList(), loadBranches()])
    mcToast.success(t('sop.branchPromoted'))
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
  }
}

function agentName(agentId: string): string {
  return agents.value.find((agent) => agent.id === agentId)?.name ?? agentId
}

async function duplicateSelected() {
  if (!selectedId.value) return
  try {
    const resp: any = await sopApi.duplicate(selectedId.value)
    const copy: SopItem = resp?.data ?? resp
    items.value.unshift(copy)
    select(copy)
    mcToast.success(t('sop.duplicated'))
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
  }
}

async function loadRevisions() {
  if (!selectedId.value) return
  try {
    if (selectedBranchId.value) {
      const resp: any = await sopApi.branchVersions(selectedBranchId.value)
      const rows = resp?.data ?? resp ?? []
      revisions.value = rows.map((row: any) => ({ ...row, status: row.status ?? 'branch' }))
    } else {
      const resp: any = await sopApi.revisions(selectedId.value)
      revisions.value = resp?.data ?? resp ?? []
    }
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
  }
}

async function toggleRevisions() {
  await openTray('revisions')
}

async function rollback(version: string) {
  if (!selectedId.value) return
  if (!window.confirm(t('sop.rollbackConfirm', { version }))) return
  try {
    if (selectedBranchId.value) {
      const resp: any = await sopApi.rollbackBranch(selectedBranchId.value, version)
      const branch: SopBranch = resp?.data ?? resp
      await loadBranches()
      editBranch(branch)
      await loadRevisions()
      mcToast.success(t('sop.rolledBack', { version }))
      return
    }
    const resp: any = await sopApi.rollback(selectedId.value, version)
    const restored: SopItem = resp?.data ?? resp
    const index = items.value.findIndex((item) => item.id === restored.id)
    if (index >= 0) items.value[index] = restored
    select(restored)
    await loadRevisions()
    mcToast.success(t('sop.rolledBack', { version }))
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
  }
}

function parseTriggers(json?: string): string[] {
  if (!json) return []
  try {
    const parsed = JSON.parse(json)
    return Array.isArray(parsed) ? parsed.map(String) : []
  } catch {
    return []
  }
}

function parseGraphOrToast(): SopGraphDef | null {
  try {
    return JSON.parse(form.graphText)
  } catch (e: any) {
    mcToast.error(t('sop.invalidJson'))
    return null
  }
}

async function validateGraph() {
  const graph = parseGraphOrToast()
  if (!graph) return
  try {
    const resp: any = await sopApi.validate(graph)
    validation.value = resp?.data ?? resp
    if (validation.value?.valid) {
      mcToast.success(t('sop.valid'))
    }
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
  }
}

async function save() {
  const graph = parseGraphOrToast()
  if (!graph) return
  saving.value = true
  try {
    const payload = {
      name: form.name.trim(),
      description: form.description.trim(),
      graph,
      triggerIntents: form.triggersText.split(',').map((s) => s.trim()).filter(Boolean),
    }
    if (selectedBranchId.value) {
      const resp: any = await sopApi.updateBranch(selectedBranchId.value, { ...payload, note: 'editor save' })
      const branch: SopBranch = resp?.data ?? resp
      const index = branches.value.findIndex((item) => item.id === branch.id)
      if (index >= 0) branches.value[index] = branch
      editBranch(branch)
      mcToast.success(t('sop.saved'))
      if (showRevisions.value) await loadRevisions()
      return
    }
    const resp: any = selectedId.value
      ? await sopApi.update(selectedId.value, payload)
      : await sopApi.create(payload)
    const saved: SopItem = resp?.data ?? resp
    if (!selectedId.value) {
      items.value.unshift(saved)
      selectedId.value = saved.id
    } else {
      const index = items.value.findIndex((item) => item.id === selectedId.value)
      if (index >= 0) items.value[index] = saved
    }
    mcToast.success(t('sop.saved'))
    if (showRevisions.value) await loadRevisions()
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
  } finally {
    saving.value = false
  }
}

async function publish() {
  if (!selectedId.value) return
  try {
    await sopApi.publish(selectedId.value)
    mcToast.success(t('sop.published'))
    await loadList()
    if (showRevisions.value) await loadRevisions()
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
  }
}

async function archive() {
  if (!selectedId.value) return
  try {
    await sopApi.archive(selectedId.value)
    mcToast.success(t('sop.archived'))
    await loadList()
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
  }
}

async function remove() {
  if (!selectedId.value) return
  if (!window.confirm(t('sop.deleteConfirm'))) return
  try {
    await sopApi.remove(selectedId.value)
    items.value = items.value.filter((item) => item.id !== selectedId.value)
    newSop()
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
  }
}

async function refresh() {
  await loadList()
  if (selectedId.value) {
    const current = items.value.find((item) => item.id === selectedId.value)
    if (current) select(current)
  }
}

onMounted(loadList)
</script>

<style scoped>
.sop-page { display: flex; flex-direction: column; gap: 16px; min-width: 0; min-height: 0; }
.page-meta-chip { display: inline-flex; align-items: center; min-height: 24px; padding: 2px 8px; border: 1px solid var(--mc-border); border-radius: var(--mc-radius-full); background: var(--mc-bg-muted); color: var(--mc-text-secondary); font-size: var(--mc-text-xs); }
.sop-context-toolbar { display: flex; align-items: center; justify-content: space-between; flex-wrap: wrap; gap: 12px; padding: 12px 16px; border: 1px solid var(--mc-border); border-radius: var(--mc-radius-lg); background: var(--mc-bg-sunken); }
.context-identity { display: flex; align-items: center; gap: 8px; min-width: 0; color: var(--mc-text-primary); font-size: var(--mc-text-sm); }
.context-identity strong { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.context-dot { width: 8px; height: 8px; flex: 0 0 auto; border-radius: var(--mc-radius-full); background: var(--mc-primary); }
.context-actions { display: flex; flex-wrap: wrap; gap: 8px; }
.context-actions .mc-btn, .editor-actions .mc-btn, .sop-tray__actions .mc-btn { min-height: 32px; padding: 0 12px; font-size: var(--mc-text-xs); }
.btn-help { width: var(--mc-control-height); padding: 0; border-color: var(--mc-border); color: var(--mc-primary); font-size: var(--mc-text-base); }
.sop-layout { display: grid; grid-template-columns: 280px minmax(0, 1fr); gap: 16px; flex: 1 1 0; min-height: 0; overflow: hidden; }
.sop-list { border: 1px solid var(--mc-border-light); border-radius: var(--mc-radius-lg); padding: 12px; overflow-y: auto; display: flex; flex-direction: column; gap: 8px; background: var(--mc-bg-sunken); }
.list-heading { display: flex; align-items: center; justify-content: space-between; gap: 8px; padding-bottom: 12px; border-bottom: 1px solid var(--mc-border); }
.panel-title { color: var(--mc-text-primary); font-size: var(--mc-text-sm); font-weight: 600; }
.list-refresh { min-height: 32px; padding: 0 10px; font-size: var(--mc-text-xs); }
.sop-list-items { display: flex; flex-direction: column; gap: 4px; }
.list-state { display: flex; flex: 1; flex-direction: column; align-items: center; justify-content: center; gap: 8px; min-height: 160px; padding: 16px; color: var(--mc-text-secondary); text-align: center; font-size: var(--mc-text-sm); }
.list-state--error { color: var(--mc-danger); }
.state-title { color: var(--mc-text-primary); font-size: var(--mc-text-sm); font-weight: 600; }
.state-detail { color: var(--mc-text-secondary); font-size: var(--mc-text-xs); line-height: 1.5; }
.loading-mark { width: 20px; height: 20px; border: 2px solid var(--mc-border); border-top-color: var(--mc-primary); border-radius: var(--mc-radius-full); animation: sop-spin 0.8s linear infinite; }
@keyframes sop-spin { to { transform: rotate(360deg); } }
.sop-item { position: relative; display: block; width: 100%; text-align: left; border: 1px solid transparent; border-radius: var(--mc-radius-md); padding: 12px; background: var(--mc-card-bg); color: var(--mc-text-primary); font: inherit; cursor: pointer; }
.sop-item:hover { background: var(--mc-bg-muted); }
.sop-item.active { border-color: var(--mc-primary); background: var(--mc-primary-bg); box-shadow: inset 3px 0 0 var(--mc-primary); }
.sop-item:focus-visible, .dock-tab:focus-visible, .sop-tray__resizer:focus-visible, .help-dialog:focus-visible { outline: 2px solid var(--mc-primary); outline-offset: 2px; }
.sop-item-title { display: block; font-weight: 600; font-size: var(--mc-text-sm); overflow-wrap: anywhere; }
.sop-item-meta { display: flex; gap: 8px; font-size: var(--mc-text-xs); color: var(--mc-text-secondary); margin-top: 6px; align-items: center; }
.status-tag { display: inline-flex; align-items: center; min-height: 20px; padding: 1px 7px; border: 1px solid var(--mc-border); border-radius: var(--mc-radius-full); background: var(--mc-bg-muted); color: var(--mc-text-secondary); text-transform: capitalize; }
.status-tag[data-status="published"] { color: var(--mc-success); background: var(--mc-success-bg); border-color: var(--mc-success); }
.status-tag[data-status="draft"] { color: var(--mc-warning); background: var(--mc-warning-bg); border-color: var(--mc-warning); }
.status-tag[data-status="branch"] { color: var(--mc-primary); background: var(--mc-primary-bg); border-color: var(--mc-primary); }
.status-tag[data-status="archived"] { color: var(--mc-text-tertiary); }
.sop-editor { border: 1px solid var(--mc-border); border-radius: var(--mc-radius-lg); padding: 16px; display: flex; flex-direction: column; gap: 16px; min-width: 0; min-height: 0; overflow-y: auto; background: var(--mc-card-bg); }
.form-row { display: grid; grid-template-columns: 96px minmax(0, 1fr); gap: 12px; align-items: center; }
.form-row label { font-size: var(--mc-text-xs); color: var(--mc-text-secondary); }
.text-input, .graph-input, .generate-input { width: 100%; min-width: 0; min-height: var(--mc-control-height); border: 1px solid var(--mc-border); border-radius: var(--mc-radius-sm); padding: 8px 12px; background: var(--mc-card-bg); color: var(--mc-text-primary); font-family: var(--mc-font-body); font-size: var(--mc-text-sm); }
.text-input:focus, .graph-input:focus, .generate-input:focus { outline: 2px solid var(--mc-primary); outline-offset: 2px; border-color: var(--mc-primary); }
.sop-meta-bar { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; padding: 12px; border: 1px solid var(--mc-border-light); border-radius: var(--mc-radius-md); background: var(--mc-bg-sunken); }
.meta-chip { display: inline-flex; align-items: center; min-height: 24px; font-size: var(--mc-text-xs); padding: 2px 8px; border: 1px solid var(--mc-border); border-radius: var(--mc-radius-full); background: var(--mc-card-bg); color: var(--mc-text-secondary); }
.meta-chip[data-status="published"] { color: var(--mc-success); background: var(--mc-success-bg); border-color: var(--mc-success); }
.meta-chip[data-status="draft"] { color: var(--mc-warning); background: var(--mc-warning-bg); border-color: var(--mc-warning); }
.meta-chip[data-status="branch"] { color: var(--mc-primary); background: var(--mc-primary-bg); border-color: var(--mc-primary); }
.meta-chip--hint { color: var(--mc-text-tertiary); }
.editor-grid { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1fr); gap: 16px; flex: 1; min-height: 0; }
.editor-column { display: flex; flex-direction: column; gap: 8px; min-width: 0; padding: 12px; border: 1px solid var(--mc-border-light); border-radius: var(--mc-radius-md); background: var(--mc-bg-sunken); }
.column-title { font-size: var(--mc-text-xs); font-weight: 600; color: var(--mc-text-secondary); text-transform: uppercase; letter-spacing: 0.04em; }
.graph-input { flex: 1; min-height: 320px; font-family: var(--mc-font-mono); font-size: var(--mc-text-xs); line-height: 1.5; border: 1px solid var(--mc-border); border-radius: var(--mc-radius-sm); padding: 12px; resize: vertical; background: var(--mc-code-bg); color: var(--mc-code-text); }
.editor-actions { display: flex; gap: 8px; flex-wrap: wrap; }
.flow-wrap { flex: 1; min-height: 320px; border: 1px solid var(--mc-border); border-radius: var(--mc-radius-sm); overflow: hidden; background: var(--mc-card-bg); }
.sop-flow { width: 100%; height: 100%; min-height: 320px; }
.sop-flow :deep(.vue-flow__node) { border: 1px solid var(--mc-primary); border-radius: var(--mc-radius-sm); background: var(--mc-primary-bg); color: var(--mc-text-primary); font-size: var(--mc-text-xs); white-space: pre-line; padding: 8px; }
.sop-flow :deep(.vue-flow__edge-path) { stroke: var(--mc-edge); }
.sop-flow :deep(.vue-flow__controls) { border-radius: var(--mc-radius-sm); box-shadow: var(--mc-shadow-soft); }
.validation { font-size: 12px; border-radius: 8px; padding: 8px 10px; background: var(--mc-success-bg); }
.validation.invalid { background: var(--mc-danger-bg); }
.valid-line { color: var(--mc-success); }
.issue-list { margin: 6px 0 0; padding-left: 18px; color: var(--mc-danger); }
.issue-list.warning { color: var(--mc-warning); }

button:disabled { opacity: 0.5; cursor: not-allowed; }
.muted { color: var(--mc-text-secondary); font-size: 12px; }
.generate-panel { border: 1px solid var(--mc-primary); border-radius: var(--mc-radius-lg); padding: 16px; background: var(--mc-primary-bg); display: flex; flex-direction: column; gap: 12px; }
.generate-panel > .column-title { color: var(--mc-text-primary); font-size: var(--mc-text-base); text-transform: none; letter-spacing: normal; }
.generate-input { min-height: 80px; font-size: var(--mc-text-sm); line-height: 1.5; border: 1px solid var(--mc-border); border-radius: var(--mc-radius-sm); padding: 8px 12px; resize: vertical; background: var(--mc-card-bg); }
.generate-input--short { min-height: 56px; }
.sop-tray { flex: 0 0 auto; min-height: 180px; display: flex; flex-direction: column; border: 1px solid var(--mc-border); border-radius: var(--mc-radius-lg); background: var(--mc-card-bg); overflow: hidden; }
.sop-tray__resizer { flex: 0 0 8px; cursor: ns-resize; background: var(--mc-border-light); border-bottom: 1px solid var(--mc-border); }
.sop-tray__resizer:hover, .sop-tray__resizer:focus-visible { background: var(--mc-primary-bg); box-shadow: inset 0 -2px 0 var(--mc-primary); }
.sop-tray__header { flex: 0 0 auto; display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; padding: 8px 12px; border-bottom: 1px solid var(--mc-border-light); background: var(--mc-bg-muted); }
.sop-tray__title { font-size: 13px; font-weight: 600; }
.sop-tray__actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.tray-select { min-width: 180px; padding: 4px 8px; }
.sop-tray__body { flex: 1; min-height: 0; overflow: auto; }
.sop-tray__inner { min-width: 1100px; padding: 8px 12px 16px; }
.tray-table { width: 100%; border-collapse: collapse; font-size: 12px; }
.tray-table th, .tray-table td { border: 1px solid var(--mc-border-light); padding: 6px 10px; text-align: left; white-space: nowrap; vertical-align: middle; }
.tray-table th { background: var(--mc-bg-muted); font-weight: 600; position: sticky; top: 0; z-index: 1; }
.tray-table tbody tr.active { background: var(--mc-primary-bg); box-shadow: inset 3px 0 0 var(--mc-primary); }
.cell-strong { font-weight: 600; }
.cell-actions { white-space: nowrap; }
.cell-actions button { margin-right: 6px; }
.sop-dock { flex: 0 0 48px; display: flex; align-items: center; gap: 8px; padding: 0 12px; border: 1px solid var(--mc-border); border-radius: var(--mc-radius-lg); background: var(--mc-bg-sunken); }
.dock-tab { border: 1px solid transparent; border-radius: 6px; padding: 6px 12px; font-size: 12px; background: transparent; color: var(--mc-text-secondary); }
.dock-tab:hover { background: var(--mc-bg-muted); }
.dock-tab.active { color: var(--mc-primary); background: var(--mc-primary-bg); border-color: var(--mc-primary); }
.dock-hint { margin-left: auto; font-size: 11px; color: var(--mc-text-tertiary); }
.dock-close { border: 1px solid var(--mc-border); border-radius: 6px; padding: 4px 10px; font-size: 12px; background: var(--mc-card-bg); }
.rev-version { font-weight: 600; }
.rev-note { color: var(--mc-text-secondary); flex: 1; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.rev-time { color: var(--mc-text-tertiary); }
.btn-help { border-color: var(--mc-border); color: var(--mc-primary); }
.sop-meta-bar { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.meta-chip { font-size: 11px; padding: 3px 8px; border-radius: 999px; background: var(--mc-bg-muted); color: var(--mc-text-secondary); }
.meta-chip[data-status="published"] { color: var(--mc-success); background: var(--mc-success-bg); }
.meta-chip[data-status="draft"] { color: var(--mc-warning); background: var(--mc-warning-bg); }
.meta-chip[data-status="branch"] { color: var(--mc-primary); background: var(--mc-primary-bg); border-color: var(--mc-primary); }
.meta-chip--hint { color: var(--mc-text-tertiary); }
.help-overlay { position: fixed; inset: 0; z-index: 2500; background: var(--mc-bg-muted); display: flex; align-items: center; justify-content: center; padding: 24px; }
.help-dialog { width: min(960px, 100%); max-height: 88vh; display: flex; flex-direction: column; border: 1px solid var(--mc-border); background: var(--mc-card-bg); border-radius: var(--mc-radius-xl); box-shadow: var(--mc-shadow-strong); overflow: hidden; }
.help-dialog__header { display: flex; justify-content: space-between; align-items: center; padding: 12px 18px; border-bottom: 1px solid var(--mc-border-light); }
.help-dialog__title { font-size: 15px; font-weight: 600; }
.help-dialog__body { padding: 18px 22px 28px; overflow-y: auto; line-height: 1.7; font-size: 13px; }
.help-dialog__body :deep(h1) { font-size: 22px; margin: 8px 0 12px; }
.help-dialog__body :deep(h2) { font-size: 17px; margin: 22px 0 10px; padding-bottom: 4px; border-bottom: 1px solid var(--mc-border-light); }
.help-dialog__body :deep(h3) { font-size: 14px; margin: 16px 0 8px; }
.help-dialog__body :deep(table) { width: 100%; border-collapse: collapse; margin: 10px 0 16px; font-size: 12px; }
.help-dialog__body :deep(th), .help-dialog__body :deep(td) { border: 1px solid var(--mc-border-light); padding: 6px 8px; text-align: left; vertical-align: top; }
.help-dialog__body :deep(th) { background: var(--mc-bg-muted); }
.help-dialog__body :deep(code) { font-family: var(--mc-font-mono); font-size: 12px; background: var(--mc-bg-muted); padding: 1px 4px; border-radius: 4px; }
.help-dialog__body :deep(pre) { background: var(--mc-bg-muted); padding: 10px 12px; border-radius: 8px; overflow-x: auto; }
.help-dialog__body :deep(pre code) { background: transparent; padding: 0; }
.help-dialog__body :deep(blockquote) { margin: 10px 0; padding: 6px 12px; border-left: 3px solid var(--mc-primary); color: var(--mc-text-secondary); background: var(--mc-primary-bg); }
@media (max-width: 1100px) {
  .sop-page { min-height: 0; overflow: visible; }
  .sop-layout { grid-template-columns: minmax(0, 1fr); flex: none; overflow: visible; }
  .sop-list { max-height: 240px; }
  .sop-editor { min-height: 520px; overflow: visible; }
  .editor-grid { grid-template-columns: minmax(0, 1fr); }
  .editor-column { min-height: 400px; }
}
@media (max-width: 720px) {
  .sop-context-toolbar { align-items: stretch; padding: 12px; }
  .context-actions { width: 100%; }
  .context-actions .mc-btn { flex: 1 1 auto; }
  .form-row { grid-template-columns: minmax(0, 1fr); gap: 6px; }
  .sop-editor { padding: 12px; }
  .editor-column { min-height: 360px; }
  .sop-tray__header, .sop-tray__actions { align-items: stretch; }
  .tray-select { min-width: 0; width: 100%; }
  .sop-tray__body { overscroll-behavior: contain; }
  .sop-dock { flex-wrap: wrap; height: auto; min-height: 48px; padding: 8px; }
  .dock-hint { display: none; }
  .help-overlay { padding: 12px; }
  .help-dialog { max-height: 92vh; }
}
</style>