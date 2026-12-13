<template>
  <div class="settings-section code-projects-section">
    <div class="mc-page-header">
      <div class="mc-page-header__main">
        <h2 class="mc-page-title">{{ t('settings.codeProjects.title') }}</h2>
        <p class="mc-page-desc">{{ t('settings.codeProjects.desc') }}</p>
      </div>
    </div>

    <McStateView
      v-if="!workspaceId"
      state="empty"
      :title="t('settings.codeProjects.noWorkspace')"
    />

    <McStateView v-else-if="loading" state="loading" :title="t('common.loading')" />

    <McStateView
      v-else-if="error"
      state="error"
      :title="error"
      :retry-text="t('common.retry', 'Retry')"
      @retry="loadDomains"
    />

    <template v-else>
    <!-- Provision panel: shown when no domain exists, or toggled from toolbar -->
    <div v-if="showProvision" class="settings-card onboarding mc-surface-card">
      <h3 class="onboarding-title mc-form-section__title">
        {{ domains.length === 0 ? t('settings.codeProjects.noDomainTitle') : t('settings.codeProjects.newDomain') }}
      </h3>
      <p class="onboarding-desc">{{ t('settings.codeProjects.noDomainDesc') }}</p>

      <div class="provision-grid">
        <label class="field">
          <span class="field-label">{{ t('settings.codeProjects.domainName') }} *</span>
          <el-input v-model="provision.name" maxlength="128" placeholder="SRM 供应链" />
        </label>
        <label class="field">
          <span class="field-label">{{ t('settings.codeProjects.domainSlug') }} *</span>
          <el-input v-model="provision.slug" maxlength="64" placeholder="srm" />
        </label>
        <label class="field field--wide">
          <span class="field-label">{{ t('settings.codeProjects.domainDescription') }}</span>
          <el-input v-model="provision.description" maxlength="255" />
        </label>
        <label class="field field--wide">
          <span class="field-label">{{ t('settings.codeProjects.domainRepo') }}</span>
          <el-input v-model="provision.gitRepoUrl" placeholder="https://git.example.com/team/repo.git" />
        </label>
        <label class="field">
          <span class="field-label">{{ t('settings.codeProjects.domainBranch') }}</span>
          <el-input v-model="provision.baseBranch" placeholder="main" />
        </label>
        <label class="field">
          <span class="field-label">{{ t('settings.codeProjects.domainCodeDir') }}</span>
          <el-input v-model="provision.codeDir" placeholder="/data/srm" />
        </label>
        <label class="field">
          <span class="field-label">{{ t('settings.codeProjects.domainConcurrency') }}</span>
          <el-input-number v-model="provision.concurrency" :min="1" :max="64" controls-position="right" class="full-width" />
        </label>
        <label class="field">
          <span class="field-label">{{ t('settings.codeProjects.domainUnitPrice') }}</span>
          <el-input-number v-model="provision.unitPricePerM" :min="0" :precision="2" :step="0.1" controls-position="right" class="full-width" />
        </label>
      </div>

      <p v-if="provisionError" class="form-error">{{ provisionError }}</p>
      <p class="onboarding-hint">{{ t('settings.codeProjects.provisionHint') }}</p>
      <button class="mc-btn mc-btn--primary" :disabled="provisioning" @click="submitProvision">
        {{ provisioning ? t('settings.codeProjects.provisioning') : t('settings.codeProjects.createDomain') }}
      </button>
    </div>

    <template v-if="domains.length > 0">
      <div class="toolbar mc-table-toolbar">
        <div class="toolbar-domain">
          <span class="field-label">{{ t('settings.codeProjects.domainLabel') }}</span>
          <el-select v-model="selectedDomainId" class="domain-select" @change="loadProjects">
            <el-option v-for="d in domains" :key="d.id" :label="d.name" :value="String(d.id)" />
          </el-select>
        </div>
        <div class="toolbar-actions">
          <button class="mc-btn mc-btn--secondary" @click="showProvision = !showProvision">
            {{ showProvision ? t('common.collapse') : '+ ' + t('settings.codeProjects.newDomain') }}
          </button>
          <button v-if="!domainInWorkspace" class="mc-btn mc-btn--primary" @click="switchToSelectedDomain">
            {{ t('settings.codeProjects.switchWorkspace') }}
          </button>
          <button v-else class="mc-btn mc-btn--primary" @click="openCreate">
            + {{ t('settings.codeProjects.newProject') }}
          </button>
        </div>
      </div>

      <McStateView
        v-if="!domainInWorkspace"
        state="empty"
        :title="t('settings.codeProjects.otherWorkspaceHint', { workspace: selectedWorkspaceName || '—' })"
      />

      <div v-else class="settings-card table-card mc-surface-card">
        <table class="data-table">
          <thead>
            <tr>
              <th>{{ t('settings.codeProjects.columns.name') }}</th>
              <th>{{ t('settings.codeProjects.columns.repo') }}</th>
              <th>{{ t('settings.codeProjects.columns.build') }}</th>
              <th class="th-center">{{ t('settings.codeProjects.columns.status') }}</th>
              <th>{{ t('settings.codeProjects.columns.actions') }}</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="p in projects" :key="p.id" class="data-row">
              <td>
                <div class="project-name">
                  {{ p.name }}
                  <span v-if="p.isDefault" class="badge-default">
                    {{ t('settings.codeProjects.defaultProject') }}
                  </span>
                </div>
                <div class="project-meta">
                  <code>{{ p.slug }}</code>
                  <span class="meta-sep">·</span>
                  <code>ID {{ p.id }}</code>
                </div>
              </td>
              <td>
                <div class="repo-url">{{ p.repoUrl || '—' }}</div>
                <div class="repo-sub">{{ p.defaultBranch || '—' }}</div>
              </td>
              <td>
                <div class="build-system">{{ p.buildSystem || 'none' }}</div>
                <div v-if="p.buildCommand" class="build-cmd"><code>{{ p.buildCommand }}</code></div>
              </td>
              <td class="th-center">
                <label class="toggle-switch">
                  <input
                    type="checkbox"
                    :checked="p.enabled !== 0"
                    @change="toggleEnabled(p, ($event.target as HTMLInputElement).checked)"
                  />
                  <span class="toggle-slider"></span>
                </label>
              </td>
              <td>
                <div class="row-actions">
                  <button class="mc-btn mc-btn--ghost btn-link" @click="copyId(p)">{{ t('settings.codeProjects.copyId') }}</button>
                  <button class="mc-btn mc-btn--ghost btn-link" @click="openEdit(p)">{{ t('common.edit') }}</button>
                  <button class="mc-btn mc-btn--ghost btn-link danger" @click="removeProject(p)">{{ t('common.delete') }}</button>
                </div>
              </td>
            </tr>
            <tr v-if="projects.length === 0 && !projectsLoading">
              <td colspan="5" class="empty-row">
                <div>{{ t('settings.codeProjects.noProjects') }}</div>
                <div class="empty-hint">{{ t('settings.codeProjects.noProjectsHint') }}</div>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </template>
    </template>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId ? t('settings.codeProjects.editProject') : t('settings.codeProjects.newProject')"
      width="760px"
      :close-on-click-modal="false"
      destroy-on-close
    >
      <div class="dialog-section">
        <h4 class="dialog-heading">{{ t('settings.codeProjects.sectionBasic') }}</h4>
        <div class="dialog-grid">
          <label class="field">
            <span class="field-label">{{ t('settings.codeProjects.projectName') }} *</span>
            <el-input v-model="form.name" maxlength="128" />
          </label>
          <label class="field">
            <span class="field-label">{{ t('settings.codeProjects.projectSlug') }} *</span>
            <el-input v-model="form.slug" maxlength="64" placeholder="default" />
          </label>
          <label class="field field--switch">
            <span class="field-label">{{ t('settings.codeProjects.defaultProject') }}</span>
            <el-switch v-model="form.isDefault" />
          </label>
          <label class="field field--switch">
            <span class="field-label">{{ t('common.enabled') }}</span>
            <el-switch v-model="form.enabled" />
          </label>
        </div>
      </div>

      <div class="dialog-section">
        <h4 class="dialog-heading">{{ t('settings.codeProjects.sectionRepo') }}</h4>
        <div class="dialog-grid">
          <label class="field field--wide">
            <span class="field-label">{{ t('settings.codeProjects.repoUrl') }}</span>
            <el-input v-model="form.repoUrl" placeholder="https://git.example.com/team/repo.git" />
          </label>
          <label class="field">
            <span class="field-label">{{ t('settings.codeProjects.defaultBranch') }}</span>
            <el-input v-model="form.defaultBranch" placeholder="main" />
          </label>
          <label class="field">
            <span class="field-label">{{ t('settings.codeProjects.sourceBranch') }}</span>
            <el-input v-model="form.sourceBranch" placeholder="prd / main" />
          </label>
          <label class="field">
            <span class="field-label">{{ t('settings.codeProjects.integrateBranch') }}</span>
            <el-input v-model="form.integrateBranch" placeholder="dev / test / uat" />
          </label>
          <label class="field">
            <span class="field-label">{{ t('settings.codeProjects.targetBranch') }}</span>
            <el-input v-model="form.targetBranch" placeholder="prd / main" />
          </label>
          <label class="field">
            <span class="field-label">{{ t('settings.codeProjects.localPath') }}</span>
            <el-input v-model="form.localPath" placeholder="/data/srm" />
          </label>
          <label class="field">
            <span class="field-label">{{ t('settings.codeProjects.vcs') }}</span>
            <el-select v-model="form.vcs" class="full-width">
              <el-option label="git" value="git" />
              <el-option label="none" value="none" />
            </el-select>
          </label>
          <label class="field">
            <span class="field-label">{{ t('settings.codeProjects.provider') }}</span>
            <el-select v-model="form.provider" class="full-width">
              <el-option v-for="opt in providers" :key="opt" :label="opt" :value="opt" />
            </el-select>
          </label>
          <label class="field">
            <span class="field-label">{{ t('settings.codeProjects.providerApiBase') }}</span>
            <el-input v-model="form.providerApiBase" placeholder="https://gitlab.example.com" />
          </label>
          <label class="field">
            <span class="field-label">{{ t('settings.codeProjects.providerProjectRef') }}</span>
            <el-input v-model="form.providerProjectRef" placeholder="group/repo" />
          </label>
        </div>
      </div>

      <div class="dialog-section">
        <h4 class="dialog-heading">{{ t('settings.codeProjects.sectionCredentials') }}</h4>
        <div class="dialog-grid">
          <label class="field">
            <span class="field-label">{{ t('settings.codeProjects.gitUsername') }}</span>
            <el-input v-model="form.gitUsername" autocomplete="off" />
          </label>
          <label class="field">
            <span class="field-label">{{ t('settings.codeProjects.gitToken') }}</span>
            <el-input
              v-model="form.gitToken"
              type="password"
              show-password
              autocomplete="new-password"
              :placeholder="tokenPlaceholder"
            />
          </label>
          <p class="field-hint field--wide">{{ t('settings.codeProjects.credentialsHint') }}</p>
          <div class="field field--wide credential-actions">
            <button class="mc-btn mc-btn--secondary" :disabled="!editingId || testing" @click="testCredential">
              {{ testing ? t('settings.codeProjects.testing') : t('settings.codeProjects.testConnection') }}
            </button>
            <button class="mc-btn mc-btn--ghost" :disabled="!form.gitTokenMasked" @click="clearCredential">
              {{ t('settings.codeProjects.clearToken') }}
            </button>
          </div>
        </div>
      </div>

      <div class="dialog-section">
        <h4 class="dialog-heading">{{ t('settings.codeProjects.sectionBuild') }}</h4>
        <div class="dialog-grid">
          <label class="field">
            <span class="field-label">{{ t('settings.codeProjects.buildSystem') }}</span>
            <el-select v-model="form.buildSystem" class="full-width">
              <el-option v-for="opt in buildSystems" :key="opt" :label="opt" :value="opt" />
            </el-select>
          </label>
          <label class="field">
            <span class="field-label">{{ t('settings.codeProjects.timeoutSecs') }}</span>
            <el-input-number v-model="form.timeoutSecs" :min="1" :max="86400" controls-position="right" class="full-width" />
          </label>
          <label class="field field--wide">
            <span class="field-label">{{ t('settings.codeProjects.buildCommand') }}</span>
            <el-input v-model="form.buildCommand" placeholder="mvn -B -DskipTests package" />
          </label>
          <label class="field field--wide">
            <span class="field-label">{{ t('settings.codeProjects.testCommand') }}</span>
            <el-input v-model="form.testCommand" placeholder="mvn -B test" />
          </label>
        </div>
      </div>

      <div class="dialog-section">
        <h4 class="dialog-heading">{{ t('settings.codeProjects.sectionToolchain') }}</h4>
        <div class="dialog-grid">
          <label class="field">
            <span class="field-label">{{ t('settings.codeProjects.toolchainHome') }}</span>
            <el-input v-model="form.toolchainHome" placeholder="/opt/toolchains" />
          </label>
          <label class="field">
            <span class="field-label">{{ t('settings.codeProjects.javaHome') }}</span>
            <el-input v-model="form.javaHome" placeholder="/opt/jdk-21" />
          </label>
          <label class="field">
            <span class="field-label">{{ t('settings.codeProjects.nodeHome') }}</span>
            <el-input v-model="form.nodeHome" placeholder="/opt/node" />
          </label>
          <label class="field field--wide">
            <span class="field-label">{{ t('settings.codeProjects.envJson') }}</span>
            <el-input v-model="form.envJson" type="textarea" :rows="2" placeholder='{"MAVEN_OPTS":"-Xmx2g"}' />
          </label>
        </div>
      </div>

      <p v-if="formError" class="form-error">{{ formError }}</p>

      <template #footer>
        <div class="dialog-footer">
          <button class="mc-btn mc-btn--secondary" @click="dialogVisible = false">{{ t('common.cancel') }}</button>
          <button class="mc-btn mc-btn--primary" :disabled="saving" @click="submitProject">
            {{ saving ? t('common.saving') : t('common.save') }}
          </button>
        </div>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import McStateView from '@/components/common/McStateView.vue'
import {
  businessDomainApi,
  codeProjectApi,
  type BusinessDomain,
  type CodeProject,
  type CodeProjectPayload,
} from '@/api/index'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'
import { mcToast } from '@/composables/useMcToast'
import { mcConfirm } from '@/components/common/useConfirm'
import { copyToClipboard } from '@/utils/clipboard'

const { t } = useI18n()
const workspaceStore = useWorkspaceStore()
const workspaceId = computed(() => workspaceStore.currentWorkspaceId)

const SLUG_RE = /^[a-zA-Z0-9][a-zA-Z0-9._-]{0,63}$/
const providers = ['none', 'gitlab', 'github', 'gitea']
const buildSystems = ['none', 'maven', 'gradle', 'npm', 'pnpm', 'yarn', 'dotnet', 'custom']

const loading = ref(true)
const error = ref('')
const domains = ref<BusinessDomain[]>([])
const selectedDomainId = ref('')
const projects = ref<CodeProject[]>([])
const projectsLoading = ref(false)
const showProvision = ref(false)

const selectedDomain = computed(
  () => domains.value.find(d => String(d.id) === selectedDomainId.value) ?? null,
)
const domainInWorkspace = computed(() =>
  selectedDomain.value != null
  && workspaceId.value != null
  && String(selectedDomain.value.workspaceId) === String(workspaceId.value),
)
const selectedWorkspaceName = computed(() => {
  const wsId = selectedDomain.value?.workspaceId
  if (wsId == null) return ''
  return workspaceStore.workspaces.find(w => String(w.id) === String(wsId))?.name ?? ''
})

const provision = reactive({
  name: '',
  slug: '',
  description: '',
  gitRepoUrl: '',
  baseBranch: 'main',
  codeDir: '',
  concurrency: 4,
  unitPricePerM: 0,
})
const provisioning = ref(false)
const provisionError = ref('')

interface ProjectForm {
  name: string
  slug: string
  isDefault: boolean
  enabled: boolean
  repoUrl: string
  defaultBranch: string
  sourceBranch: string
  integrateBranch: string
  targetBranch: string
  localPath: string
  vcs: string
  provider: string
  providerApiBase: string
  providerProjectRef: string
  gitUsername: string
  gitToken: string
  gitTokenMasked: string
  buildSystem: string
  buildCommand: string
  testCommand: string
  timeoutSecs: number
  toolchainHome: string
  javaHome: string
  nodeHome: string
  envJson: string
}

const emptyForm = (): ProjectForm => ({
  name: '',
  slug: '',
  isDefault: false,
  enabled: true,
  repoUrl: '',
  defaultBranch: 'main',
  sourceBranch: 'prd',
  integrateBranch: 'dev',
  targetBranch: 'prd',
  localPath: '',
  vcs: 'git',
  provider: 'none',
  providerApiBase: '',
  providerProjectRef: '',
  gitUsername: '',
  gitToken: '',
  gitTokenMasked: '',
  buildSystem: 'none',
  buildCommand: '',
  testCommand: '',
  timeoutSecs: 600,
  toolchainHome: '',
  javaHome: '',
  nodeHome: '',
  envJson: '',
})

const dialogVisible = ref(false)
const editingId = ref<string | null>(null)
const saving = ref(false)
const formError = ref('')
const form = reactive<ProjectForm>(emptyForm())
const tokenDirty = ref(false)
const testing = ref(false)
const tokenPlaceholder = computed(() => form.gitTokenMasked
  ? t('settings.codeProjects.gitTokenConfigured', { masked: form.gitTokenMasked })
  : t('settings.codeProjects.gitTokenNotConfigured'))

async function loadDomains() {
  loading.value = true
  error.value = ''
  try {
    const resp: any = await businessDomainApi.list()
    const all: BusinessDomain[] = (resp?.data ?? [])
      .slice()
      .sort((a: BusinessDomain, b: BusinessDomain) => a.name.localeCompare(b.name))
    domains.value = all
    showProvision.value = all.length === 0
    if (!all.some(d => String(d.id) === selectedDomainId.value)) {
      const own = all.find(d => workspaceId.value != null
        && String(d.workspaceId) === String(workspaceId.value))
      selectedDomainId.value = own ? String(own.id) : (all[0] ? String(all[0].id) : '')
    }
    await loadProjects()
  } catch (e: any) {
    error.value = e?.message ?? String(e)
  } finally {
    loading.value = false
  }
}

async function loadProjects() {
  if (!domainInWorkspace.value) {
    projects.value = []
    return
  }
  projectsLoading.value = true
  try {
    const resp: any = await codeProjectApi.list(selectedDomainId.value)
    projects.value = resp?.data ?? []
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
    projects.value = []
  } finally {
    projectsLoading.value = false
  }
}

async function switchToSelectedDomain() {
  const target = selectedDomain.value
  if (target?.workspaceId == null) return
  await workspaceStore.fetchWorkspaces()
  await workspaceStore.switchWorkspace(String(target.workspaceId))
  await loadDomains()
}

async function submitProvision() {
  provisionError.value = ''
  const name = provision.name.trim()
  const slug = provision.slug.trim()
  if (!name || !slug) {
    provisionError.value = t('settings.codeProjects.required')
    return
  }
  if (!SLUG_RE.test(slug)) {
    provisionError.value = t('settings.codeProjects.invalidSlug')
    return
  }
  provisioning.value = true
  try {
    const resp: any = await businessDomainApi.provision({
      name,
      slug,
      description: provision.description.trim() || undefined,
      gitRepoUrl: provision.gitRepoUrl.trim() || undefined,
      baseBranch: provision.baseBranch.trim() || undefined,
      codeDir: provision.codeDir.trim() || undefined,
      concurrency: provision.concurrency,
      unitPricePerM: provision.unitPricePerM,
    })
    const created: BusinessDomain | undefined = resp?.data
    mcToast.success(t('settings.codeProjects.provisioned', { name: created?.name ?? name }))
    // Each domain lives in its own workspace; APIs are workspace-scoped, so
    // switch before reloading or the project list would 404.
    if (created?.workspaceId != null) {
      await workspaceStore.fetchWorkspaces()
      await workspaceStore.switchWorkspace(String(created.workspaceId))
    }
    Object.assign(provision, {
      name: '', slug: '', description: '', gitRepoUrl: '',
      baseBranch: 'main', codeDir: '', concurrency: 4, unitPricePerM: 0,
    })
    await loadDomains()
  } catch (e: any) {
    provisionError.value = e?.message ?? String(e)
  } finally {
    provisioning.value = false
  }
}

function resetForm(next: ProjectForm) {
  Object.assign(form, next)
}

function openCreate() {
  editingId.value = null
  formError.value = ''
  tokenDirty.value = false
  resetForm(emptyForm())
  dialogVisible.value = true
}

function openEdit(p: CodeProject) {
  editingId.value = String(p.id)
  formError.value = ''
  tokenDirty.value = false
  resetForm({
    name: p.name ?? '',
    slug: p.slug ?? '',
    isDefault: Boolean(p.isDefault),
    enabled: p.enabled !== 0,
    repoUrl: p.repoUrl ?? '',
    defaultBranch: p.defaultBranch ?? '',
    sourceBranch: p.sourceBranch ?? p.defaultBranch ?? 'prd',
    integrateBranch: p.integrateBranch ?? 'dev',
    targetBranch: p.targetBranch ?? p.defaultBranch ?? 'prd',
    localPath: p.localPath ?? '',
    vcs: p.vcs || 'git',
    provider: p.provider || 'none',
    providerApiBase: p.providerApiBase ?? '',
    providerProjectRef: p.providerProjectRef ?? '',
    gitUsername: p.gitUsername ?? '',
    gitToken: '',
    gitTokenMasked: p.gitTokenMasked ?? '',
    buildSystem: p.buildSystem || 'none',
    buildCommand: p.buildCommand ?? '',
    testCommand: p.testCommand ?? '',
    timeoutSecs: p.timeoutSecs ?? 600,
    toolchainHome: p.toolchainHome ?? '',
    javaHome: p.javaHome ?? '',
    nodeHome: p.nodeHome ?? '',
    envJson: p.envJson ?? '',
  })
  dialogVisible.value = true
}

async function submitProject() {
  formError.value = ''
  const name = form.name.trim()
  const slug = form.slug.trim()
  if (!name || !slug) {
    formError.value = t('settings.codeProjects.required')
    return
  }
  if (!SLUG_RE.test(slug)) {
    formError.value = t('settings.codeProjects.invalidSlug')
    return
  }
  if (!selectedDomainId.value) {
    formError.value = t('settings.codeProjects.noDomainTitle')
    return
  }
  const payload: CodeProjectPayload = {
    name,
    slug,
    isDefault: form.isDefault,
    enabled: form.enabled ? 1 : 0,
    repoUrl: form.repoUrl.trim(),
    defaultBranch: form.defaultBranch.trim(),
    sourceBranch: form.sourceBranch.trim(),
    integrateBranch: form.integrateBranch.trim(),
    targetBranch: form.targetBranch.trim(),
    localPath: form.localPath.trim(),
    vcs: form.vcs,
    provider: form.provider,
    providerApiBase: form.providerApiBase.trim(),
    providerProjectRef: form.providerProjectRef.trim(),
    gitUsername: form.gitUsername.trim(),
    buildSystem: form.buildSystem,
    buildCommand: form.buildCommand.trim(),
    testCommand: form.testCommand.trim(),
    timeoutSecs: Number(form.timeoutSecs) || 600,
    toolchainHome: form.toolchainHome.trim(),
    javaHome: form.javaHome.trim(),
    nodeHome: form.nodeHome.trim(),
    envJson: form.envJson.trim(),
  }
  if (tokenDirty.value) payload.gitToken = form.gitToken.trim()
  saving.value = true
  try {
    if (editingId.value) {
      await codeProjectApi.update(editingId.value, payload)
      mcToast.success(t('settings.codeProjects.updated'))
    } else {
      await codeProjectApi.create({ ...payload, businessDomainId: selectedDomainId.value })
      mcToast.success(t('settings.codeProjects.created'))
    }
    dialogVisible.value = false
    tokenDirty.value = false
    await loadProjects()
  } catch (e: any) {
    formError.value = e?.message ?? String(e)
  } finally {
    saving.value = false
  }
}

function clearCredential() {
  form.gitToken = ''
  form.gitTokenMasked = ''
  tokenDirty.value = true
}

async function testCredential() {
  if (!editingId.value) return
  testing.value = true
  try {
    const response: any = await codeProjectApi.testConnection(editingId.value)
    const result = response?.data ?? response
    if (result?.ok) {
      mcToast.success(t('settings.codeProjects.testOk', { n: result.headCount ?? 0 }))
    } else {
      mcToast.error(t('settings.codeProjects.testFailed', { msg: result?.message ?? '' }))
    }
  } catch (e: any) {
    mcToast.error(t('settings.codeProjects.testFailed', { msg: e?.message ?? String(e) }))
  } finally {
    testing.value = false
  }
}

async function toggleEnabled(p: CodeProject, next: boolean) {
  try {
    await codeProjectApi.update(p.id, { enabled: next ? 1 : 0 })
    p.enabled = next ? 1 : 0
    mcToast.success(t(next ? 'settings.codeProjects.enabledOn' : 'settings.codeProjects.enabledOff',
      { name: p.name }))
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
    await loadProjects()
  }
}

async function removeProject(p: CodeProject) {
  const ok = await mcConfirm({
    title: t('settings.codeProjects.deleteTitle'),
    message: t('settings.codeProjects.deleteConfirm', { name: p.name }),
    tone: 'danger',
    confirmText: t('common.delete'),
  })
  if (!ok) return
  try {
    await codeProjectApi.remove(p.id)
    mcToast.success(t('settings.codeProjects.deleted'))
    await loadProjects()
  } catch (e: any) {
    mcToast.error(e?.message ?? String(e))
  }
}

async function copyId(p: CodeProject) {
  try {
    await copyToClipboard(String(p.id))
    mcToast.success(t('common.copied'))
  } catch {
    mcToast.error(t('common.copyFailed'))
  }
}

watch(
  () => workspaceStore.currentWorkspaceId,
  () => { void loadDomains() },
)

onMounted(() => {
  void loadDomains()
})
</script>

<style scoped>
.settings-section { width: 100%; }

.settings-card {
  padding: 18px;
  width: 100%;
}

.onboarding { display: flex; flex-direction: column; gap: 14px; }
.onboarding-desc { margin: 0; font-size: 13px; line-height: 1.6; color: var(--mc-text-secondary); max-width: 760px; }
.onboarding-hint { margin: 0; font-size: 12px; color: var(--mc-text-tertiary); }

.provision-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 16px;
}

.settings-section .toolbar {
  align-items: flex-end;
  justify-content: space-between;
  gap: 16px;
}

.toolbar-domain { display: flex; flex-direction: column; gap: 6px; }
.toolbar-actions { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.domain-select { width: 280px; }

.field { display: flex; flex-direction: column; gap: 6px; min-width: 0; }
.field--wide { grid-column: span 2; }
.field--switch { align-items: flex-start; }
.field-label { font-size: 12px; font-weight: 600; color: var(--mc-text-secondary); }
.field-hint { margin: 0; font-size: 12px; color: var(--mc-text-tertiary); }
.credential-actions { flex-direction: row; gap: 10px; flex-wrap: wrap; }
.full-width { width: 100%; }

.table-card { padding: 0; overflow-x: auto; }
.data-table { width: 100%; border-collapse: collapse; }
.data-table th {
  text-align: left;
  font-size: 12px;
  font-weight: 600;
  color: var(--mc-text-tertiary);
  padding: 12px 16px;
  background: var(--mc-bg-sunken);
  border-bottom: 1px solid var(--mc-border);
  white-space: nowrap;
}
.data-table td {
  padding: 12px 16px;
  border-bottom: 1px solid var(--mc-border-light);
  vertical-align: top;
  font-size: 13px;
  color: var(--mc-text-primary);
}
.data-table tr:last-child td { border-bottom: none; }
.th-center { text-align: center; }
.data-table th.th-center,
.data-table td.th-center { text-align: center; }

.project-name { display: flex; align-items: center; gap: 8px; font-weight: 600; }
.project-meta { margin-top: 4px; font-size: 11px; color: var(--mc-text-tertiary); }
.project-meta code { font-family: var(--mc-font-mono, ui-monospace, Menlo, monospace); }
.meta-sep { margin: 0 4px; }

.badge-default {
  font-size: 10px;
  font-weight: 600;
  padding: 1px 8px;
  border-radius: 999px;
  background: var(--mc-primary);
  color: var(--mc-text-inverse);
  letter-spacing: 0.02em;
}

.repo-url { word-break: break-all; }
.repo-sub { margin-top: 4px; font-size: 11px; color: var(--mc-text-tertiary); }
.build-system { font-weight: 600; }
.build-cmd { margin-top: 4px; font-size: 11px; color: var(--mc-text-tertiary); word-break: break-all; }

.toggle-switch { position: relative; display: inline-flex; width: 40px; height: 22px; }
.toggle-switch input { opacity: 0; width: 0; height: 0; }
.toggle-slider { position: absolute; inset: 0; cursor: pointer; background: var(--mc-border); border-radius: 999px; transition: 0.2s; }
.toggle-slider::before { content: ''; position: absolute; width: 16px; height: 16px; left: 3px; top: 3px; background: var(--mc-bg-elevated); border-radius: 50%; transition: 0.2s; }
.toggle-switch input:checked + .toggle-slider { background: var(--mc-primary); }
.toggle-switch input:checked + .toggle-slider::before { transform: translateX(18px); }

.row-actions { display: flex; gap: 4px; white-space: nowrap; }
.row-actions .btn-link { min-height: 28px; padding: 0 8px; font-size: 13px; font-weight: 500; color: var(--mc-primary); }
.row-actions .btn-link.danger { color: var(--mc-danger); }

.empty-row {
  text-align: center;
  color: var(--mc-text-secondary);
  padding: 28px 16px;
}
.empty-hint { margin-top: 6px; font-size: 12px; color: var(--mc-text-tertiary); }

.form-error {
  margin: 8px 0 0;
  font-size: 13px;
  color: var(--el-color-danger);
}

.dialog-section { margin-bottom: 18px; }
.dialog-heading {
  margin: 0 0 10px;
  font-size: 13px;
  font-weight: 700;
  color: var(--mc-text-primary);
  padding-bottom: 6px;
  border-bottom: 1px solid var(--mc-border-light);
}
.dialog-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 12px 16px;
}
.dialog-footer { display: flex; justify-content: flex-end; gap: 10px; }

@media (max-width: 900px) {
  .provision-grid, .dialog-grid { grid-template-columns: 1fr; }
  .field--wide { grid-column: span 1; }
  .settings-section .toolbar { flex-direction: column; align-items: stretch; }
  .domain-select { width: 100%; }
}
</style>
