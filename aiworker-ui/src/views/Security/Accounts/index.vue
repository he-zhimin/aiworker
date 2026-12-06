<template>
  <div class="settings-section">
    <div class="mc-page-header">
      <div class="mc-page-header__main">
        <h2 class="mc-page-title">{{ t('security.accounts.title') }}</h2>
        <p class="mc-page-desc">{{ t('security.accounts.desc') }}</p>
      </div>
      <div class="mc-page-header__actions">
        <button class="mc-btn mc-btn--primary" type="button" @click="openCreate">
          + {{ t('security.accounts.addAccount') }}
        </button>
        <button class="mc-btn mc-btn--secondary" type="button" @click="load">
          {{ t('common.reset') }}
        </button>
      </div>
    </div>

    <div class="rules-table-wrapper">
      <McStateView v-if="loading" state="loading" :title="t('common.loading')" />
      <McStateView v-else-if="users.length === 0" state="empty" :title="t('security.accounts.empty')" />
      <table v-else class="rules-table">
        <thead>
          <tr>
            <th>{{ t('security.accounts.columns.user') }}</th>
            <th>{{ t('security.accounts.columns.role') }}</th>
            <th>{{ t('security.accounts.columns.visibility') }}</th>
            <th style="width: 120px;">{{ t('security.accounts.columns.actions') }}</th>
          </tr>
        </thead>
        <tbody>
          <tr v-for="user in users" :key="String(user.id)">
            <td>
              <div class="account-user">
                <img v-if="user.avatar" class="account-user__avatar" :src="user.avatar" alt="" />
                <div v-else class="account-user__avatar account-user__avatar--initial">
                  {{ (user.nickname || user.username || 'U').charAt(0).toUpperCase() }}
                </div>
                <div class="account-user__info">
                  <span class="account-user__name">{{ user.nickname || user.username }}</span>
                  <span v-if="user.username" class="account-user__username">@{{ user.username }}</span>
                </div>
              </div>
            </td>
            <td>
              <span class="role-chip" :class="{ 'is-lead': user.role === 'admin' }">
                {{ user.role === 'admin' ? t('nav.roleAdmin') : t('nav.roleUser') }}
              </span>
            </td>
            <td>
              <span class="visibility-chip" :class="{ 'is-restricted': !isAdmin(user) && user.agentScope === 'assigned' }">
                {{ visibilityLabel(user) }}
              </span>
            </td>
            <td>
              <div v-if="!isAdmin(user)" class="row-actions">
                <button
                  type="button"
                  class="action-btn"
                  :title="t('security.accounts.edit')"
                  @click="openEdit(user)"
                >
                  <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <path d="M11 4H4a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h14a2 2 0 0 0 2-2v-7"/>
                    <path d="M18.5 2.5a2.121 2.121 0 0 1 3 3L12 15l-4 1 1-4 9.5-9.5z"/>
                  </svg>
                </button>
                <button
                  type="button"
                  class="action-btn danger"
                  :title="t('security.accounts.deleteAccount')"
                  @click="removeUser(user)"
                >
                  <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <polyline points="3 6 5 6 21 6"/>
                    <path d="M19 6v14a2 2 0 0 1-2 2H7a2 2 0 0 1-2-2V6m3 0V4a1 1 0 0 1 1-1h4a1 1 0 0 1 1 1v2"/>
                  </svg>
                </button>
              </div>
              <span v-else class="text-muted">{{ t('security.accounts.adminAll') }}</span>
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <Teleport to="body">
      <div v-if="editingUser" class="modal-overlay" @click.self="closeEdit">
        <div class="modal modal--wide">
          <div class="modal-header">
            <h3>{{ t('security.accounts.editTitle', { name: editingUser.nickname || editingUser.username }) }}</h3>
            <button class="modal-close" type="button" :aria-label="t('common.close')" :title="t('common.close')" @click="closeEdit">&times;</button>
          </div>
          <div class="modal-body">
            <div class="form-group">
              <label class="form-label">{{ t('security.accounts.scope') }}</label>
              <div class="scope-switch">
                <button
                  type="button"
                  class="scope-option"
                  :class="{ active: editScope === 'all' }"
                  @click="editScope = 'all'"
                >{{ t('security.accounts.scopeAll') }}</button>
                <button
                  type="button"
                  class="scope-option"
                  :class="{ active: editScope === 'assigned' }"
                  @click="editScope = 'assigned'"
                >{{ t('security.accounts.scopeAssigned') }}</button>
              </div>
            </div>

            <div class="form-group password-reset">
              <label class="form-label">{{ t('security.accounts.resetPassword') }}</label>
              <div class="password-row">
                <input
                  v-model="newPassword"
                  :type="showPassword ? 'text' : 'password'"
                  class="form-input"
                  :placeholder="t('security.accounts.resetPasswordPlaceholder')"
                />
                <button
                  class="mc-btn mc-btn--secondary password-icon-btn"
                  type="button"
                  :title="showPassword ? t('security.accounts.hidePassword') : t('security.accounts.showPassword')"
                  @click="showPassword = !showPassword"
                >
                  <svg v-if="showPassword" width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <path d="M17.94 17.94A10.07 10.07 0 0 1 12 20c-7 0-11-8-11-8a18.45 18.45 0 0 1 5.06-5.94"/>
                    <path d="M9.9 4.24A9.12 9.12 0 0 1 12 4c7 0 11 8 11 8a18.5 18.5 0 0 1-2.16 3.19"/>
                    <line x1="1" y1="1" x2="23" y2="23"/>
                  </svg>
                  <svg v-else width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                    <path d="M1 12s4-8 11-8 11 8 11 8-4 8-11 8-11-8-11-8z"/>
                    <circle cx="12" cy="12" r="3"/>
                  </svg>
                </button>
                <button
                  class="mc-btn mc-btn--secondary"
                  type="button"
                  @click="generatePassword"
                >{{ t('security.accounts.generatePassword') }}</button>
                <button
                  class="mc-btn mc-btn--primary"
                  type="button"
                  :disabled="resetting || !newPassword"
                  @click="resetPassword"
                >{{ resetting ? t('common.processing') : t('security.accounts.resetPasswordAction') }}</button>
              </div>
              <p class="form-hint">{{ t('security.accounts.resetPasswordHint') }}</p>
              <div v-if="lastResetPassword" class="password-result">
                <span>{{ t('security.accounts.passwordResetResult') }}</span>
                <code>{{ lastResetPassword }}</code>
                <button type="button" class="password-result__copy" @click="copyPassword">
                  {{ t('security.accounts.copyPassword') }}
                </button>
              </div>
            </div>

            <div v-if="editScope === 'assigned'" class="form-group">
              <div class="assign-toolbar">
                <label class="form-label">{{ t('security.accounts.pickEmployees') }}</label>
                <input v-model="agentSearch" class="form-input assign-search" :placeholder="t('common.search')" />
              </div>
              <div class="assign-grid">
                <button
                  v-for="agent in filteredAgents"
                  :key="String(agent.id)"
                  type="button"
                  class="assign-item"
                  :class="{ active: selectedAgentIds.includes(String(agent.id)) }"
                  @click="toggleAgent(String(agent.id))"
                >
                  <span class="assign-item__avatar">
                    <AgentAvatar
                      :icon="agent.icon"
                      :seed="agent.id"
                      :role="agentAvatarRoleText(agent)"
                      :alt="agent.name"
                    />
                  </span>
                  <span class="assign-item__name">{{ agent.name }}</span>
                  <span class="assign-item__check">{{ selectedAgentIds.includes(String(agent.id)) ? '✓' : '' }}</span>
                </button>
                <p v-if="filteredAgents.length === 0" class="form-hint">{{ t('security.accounts.noEmployees') }}</p>
              </div>
            </div>
          </div>
          <div class="modal-footer">
            <button class="mc-btn mc-btn--secondary" type="button" @click="closeEdit">{{ t('common.cancel') }}</button>
            <button class="mc-btn mc-btn--primary" type="button" :disabled="saving" @click="save">
              {{ saving ? t('common.processing') : t('common.confirm') }}
            </button>
          </div>
        </div>
      </div>
    </Teleport>

    <Teleport to="body">
      <div v-if="showCreate" class="modal-overlay" @click.self="showCreate = false">
        <div class="modal">
          <div class="modal-header">
            <h3>{{ t('security.accounts.createTitle') }}</h3>
            <button class="modal-close" type="button" :aria-label="t('common.close')" :title="t('common.close')" @click="showCreate = false">&times;</button>
          </div>
          <div class="modal-body">
            <div class="form-group">
              <label class="form-label">{{ t('security.accounts.columns.user') }} *</label>
              <input v-model.trim="createForm.username" class="form-input" :placeholder="t('security.accounts.usernamePlaceholder')" />
            </div>
            <div class="form-group">
              <label class="form-label">{{ t('security.accounts.password') }} *</label>
              <input v-model="createForm.password" type="password" class="form-input" :placeholder="t('security.accounts.passwordPlaceholder')" />
            </div>
            <div class="form-group">
              <label class="form-label">{{ t('security.accounts.nickname') }}</label>
              <input v-model.trim="createForm.nickname" class="form-input" :placeholder="t('security.accounts.nicknamePlaceholder')" />
            </div>
            <div class="form-group">
              <label class="form-label">{{ t('security.accounts.columns.role') }}</label>
              <select v-model="createForm.role" class="form-input">
                <option value="user">{{ t('nav.roleUser') }}</option>
                <option value="admin">{{ t('nav.roleAdmin') }}</option>
              </select>
            </div>
          </div>
          <div class="modal-footer">
            <button class="mc-btn mc-btn--secondary" type="button" @click="showCreate = false">{{ t('common.cancel') }}</button>
            <button class="mc-btn mc-btn--primary" type="button" :disabled="creating" @click="submitCreate">
              {{ creating ? t('common.processing') : t('security.accounts.createAccount') }}
            </button>
          </div>
        </div>
      </div>
    </Teleport>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { authApi, agentApi } from '@/api/index'
import AgentAvatar from '@/components/agents/AgentAvatar.vue'
import { agentAvatarRoleText } from '@/utils/agentAvatars'
import { mcToast } from '@/composables/useMcToast'
import { mcConfirm } from '@/components/common/useConfirm'
import { copyToClipboard } from '@/utils/clipboard'
import McStateView from '@/components/common/McStateView.vue'
import type { Agent } from '@/types/index'

interface AccountUser {
  id: string | number
  username?: string
  nickname?: string
  avatar?: string | null
  role?: string
  agentScope?: string
}

const { t } = useI18n()

const users = ref<AccountUser[]>([])
const agents = ref<Agent[]>([])
const loading = ref(false)
const saving = ref(false)
const showCreate = ref(false)
const creating = ref(false)
const createForm = ref({
  username: '',
  password: '',
  nickname: '',
  role: 'user',
})
const editingUser = ref<AccountUser | null>(null)
const newPassword = ref('')
const showPassword = ref(false)
const lastResetPassword = ref('')
const resetting = ref(false)
const editScope = ref<'all' | 'assigned'>('all')
const selectedAgentIds = ref<string[]>([])
const agentSearch = ref('')

const filteredAgents = computed(() => {
  const q = agentSearch.value.trim().toLowerCase()
  if (!q) return agents.value
  return agents.value.filter(agent => agent.name.toLowerCase().includes(q))
})

function isAdmin(user: AccountUser): boolean {
  return (user.role || '').toLowerCase() === 'admin'
}

function visibilityLabel(user: AccountUser): string {
  if (isAdmin(user)) return t('security.accounts.allEmployees')
  return user.agentScope === 'assigned'
    ? t('security.accounts.assignedEmployees')
    : t('security.accounts.allEmployees')
}

async function load() {
  loading.value = true
  try {
    const [userRes, agentRes]: any = await Promise.all([
      authApi.listUsers(),
      agentApi.allWorkspaces(),
    ])
    users.value = userRes?.data || []
    agents.value = agentRes?.data || []
  } catch {
    mcToast.error(t('security.accounts.loadFailed'))
  } finally {
    loading.value = false
  }
}

function openCreate() {
  createForm.value = { username: '', password: '', nickname: '', role: 'user' }
  showCreate.value = true
}

async function submitCreate() {
  if (!createForm.value.username || !createForm.value.password) {
    mcToast.error(t('security.accounts.createRequired'))
    return
  }
  creating.value = true
  try {
    await authApi.createUser({ ...createForm.value })
    mcToast.success(t('security.accounts.created'))
    showCreate.value = false
    await load()
  } catch (e: any) {
    mcToast.error(e?.message || t('security.accounts.createFailed'))
  } finally {
    creating.value = false
  }
}

async function removeUser(user: AccountUser) {
  const ok = await mcConfirm({
    title: t('security.accounts.deleteAccount'),
    message: t('security.accounts.deleteConfirm', { name: user.nickname || user.username || '' }),
    tone: 'danger',
  })
  if (!ok) return
  try {
    await authApi.deleteUser(user.id)
    mcToast.success(t('security.accounts.deleted'))
    await load()
  } catch (e: any) {
    mcToast.error(e?.message || t('security.accounts.deleteFailed'))
  }
}

async function openEdit(user: AccountUser) {
  editingUser.value = user
  editScope.value = user.agentScope === 'assigned' ? 'assigned' : 'all'
  selectedAgentIds.value = []
  agentSearch.value = ''
  newPassword.value = ''
  showPassword.value = false
  lastResetPassword.value = ''
  try {
    const res: any = await authApi.getAgentAccess(user.id)
    editScope.value = res?.data?.scope === 'assigned' ? 'assigned' : 'all'
    selectedAgentIds.value = (res?.data?.agentIds || []).map((id: any) => String(id))
  } catch {
    mcToast.error(t('security.accounts.loadAccessFailed'))
  }
}

function closeEdit() {
  editingUser.value = null
}

function generatePassword() {
  const chars = 'ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnopqrstuvwxyz23456789!@#$%'
  const values = crypto.getRandomValues(new Uint32Array(14))
  newPassword.value = Array.from(values, value => chars[value % chars.length]).join('')
  showPassword.value = true
  lastResetPassword.value = ''
}

async function resetPassword() {
  if (!editingUser.value || !newPassword.value) return
  resetting.value = true
  try {
    const value = newPassword.value
    await authApi.resetUserPassword(editingUser.value.id, value)
    lastResetPassword.value = value
    mcToast.success(t('security.accounts.resetPasswordSuccess'))
  } catch (e: any) {
    mcToast.error(e?.message || t('security.accounts.resetPasswordFailed'))
  } finally {
    resetting.value = false
  }
}

async function copyPassword() {
  if (!lastResetPassword.value) return
  try {
    await copyToClipboard(lastResetPassword.value)
    mcToast.success(t('security.accounts.copiedPassword'))
  } catch {
    mcToast.error(t('security.accounts.copyFailed'))
  }
}

function toggleAgent(id: string) {
  const index = selectedAgentIds.value.indexOf(id)
  if (index >= 0) selectedAgentIds.value.splice(index, 1)
  else selectedAgentIds.value.push(id)
}

async function save() {
  if (!editingUser.value) return
  saving.value = true
  try {
    await authApi.setAgentAccess(
      editingUser.value.id,
      editScope.value,
      editScope.value === 'assigned' ? selectedAgentIds.value : [],
    )
    mcToast.success(t('security.accounts.saved'))
    closeEdit()
    await load()
  } catch {
    mcToast.error(t('security.accounts.saveFailed'))
  } finally {
    saving.value = false
  }
}

onMounted(load)
</script>

<style scoped>
@import '../shared.css';

.row-actions {
  display: flex;
  align-items: center;
  gap: 4px;
}
.account-user {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 0;
}
.account-user__avatar {
  width: 34px;
  height: 34px;
  border-radius: 50%;
  object-fit: cover;
  flex-shrink: 0;
  background: var(--accounts-account-user-avatar-bg);
}
.account-user__avatar--initial {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  background: var(--mc-primary);
  color: var(--accounts-account-user-avatar-initial-text);
  font-size: 13px;
  font-weight: 600;
}
.account-user__info {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}
.account-user__name {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--mc-text-primary);
}
.account-user__username {
  font-size: 11.5px;
  color: var(--mc-text-tertiary);
}
.visibility-chip {
  display: inline-flex;
  padding: 2px 9px;
  border-radius: 999px;
  background: var(--mc-bg-sunken);
  color: var(--mc-text-secondary);
  font-size: 11.5px;
  font-weight: 600;
}
.visibility-chip.is-restricted {
  background: var(--mc-primary-bg);
  color: var(--mc-primary);
}
.password-row {
  display: flex;
  align-items: center;
  gap: 8px;
}
.password-row .form-input {
  flex: 1;
}
.password-icon-btn {
  padding: 8px 10px;
}
.password-result {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-top: 6px;
  padding: 8px 10px;
  border-radius: 8px;
  background: var(--mc-bg-sunken);
  font-size: 12px;
  color: var(--mc-text-secondary);
}
.password-result code {
  font-family: 'JetBrains Mono', 'Fira Code', 'Consolas', monospace;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--mc-text-primary);
  word-break: break-all;
}
.password-result__copy {
  margin-left: auto;
  border: 0;
  background: transparent;
  color: var(--mc-primary);
  font-size: 12px;
  font-weight: 600;
  cursor: pointer;
  flex-shrink: 0;
}
.scope-switch {
  display: inline-flex;
  gap: 4px;
  padding: 3px;
  border-radius: 10px;
  background: var(--mc-bg-sunken);
  align-self: flex-start;
}
.scope-option {
  border: 0;
  border-radius: 8px;
  padding: 7px 14px;
  background: transparent;
  color: var(--mc-text-secondary);
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
}
.scope-option.active {
  background: var(--mc-card-bg);
  color: var(--mc-primary);
}
.assign-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
}
.assign-search {
  max-width: 220px;
}
.assign-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(190px, 1fr));
  gap: 8px;
  max-height: 330px;
  overflow-y: auto;
  padding-right: 4px;
}
.assign-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 7px 9px;
  border: 1px solid var(--mc-border-light);
  border-radius: 10px;
  background: var(--mc-bg-elevated);
  cursor: pointer;
  text-align: left;
  font-family: inherit;
}
.assign-item:hover {
  border-color: var(--mc-primary);
}
.assign-item.active {
  border-color: var(--mc-primary);
  background: var(--mc-primary-bg);
}
.assign-item__avatar {
  width: 26px;
  height: 26px;
  border-radius: 50%;
  overflow: hidden;
  flex-shrink: 0;
  background: var(--accounts-assign-item-avatar-bg);
}
.assign-item__name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12.5px;
  color: var(--mc-text-primary);
}
.assign-item__check {
  width: 14px;
  flex-shrink: 0;
  color: var(--mc-primary);
  font-size: 12px;
  font-weight: 700;
}

/* Narrow viewports: scroll the table inside its container. */
.rules-table-wrapper { overflow-x: auto; }
.rules-table { min-width: 640px; }

/* Keyboard focus stays visible on the raw buttons in this page. */
.scope-option:focus-visible,
.assign-item:focus-visible,
.password-result__copy:focus-visible {
  outline: 2px solid var(--mc-primary);
  outline-offset: 2px;
}
</style>