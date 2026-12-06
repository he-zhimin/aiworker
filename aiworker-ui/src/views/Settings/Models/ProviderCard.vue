<template>
  <div class="card">
    <!-- HEADLINE: icon · name · status pill -->
    <!-- Note: the "active" left rail lives on the outer .provider-card
         wrapper (in index.vue) so it can ride the wrapper's border-radius
         via inset box-shadow — pulling it into this child made it leak
         outside the rounded corners. -->

    <div class="card-headline">
      <span class="provider-icon-shell">
        <img
          :src="getProviderIcon(provider.id)"
          :alt="provider.name"
          class="provider-icon"
          @error="onIconError"
        />
      </span>
      <div class="card-headline__meta">
        <h3 class="provider-name">{{ provider.name }}</h3>
        <p class="provider-id">{{ provider.id }}</p>
      </div>
      <span
        class="status-pill"
        :class="`status-pill--${headlineStatus.tone}`"
        :title="headlineStatus.title"
      >
        <span v-if="headlineStatus.dot" class="status-pill__dot"></span>
        {{ headlineStatus.label }}
      </span>
    </div>

    <!-- SUBLINE: model count + active marker -->
    <p class="card-subline">
      {{ t('settings.model.modelCountAvailable', { count: totalModelCount }) }}
      <span v-if="isProviderActive(provider)" class="card-subline__active">
        · {{ t('settings.model.active') }}
      </span>
      <span
        v-if="provider.fallbackPriority && provider.fallbackPriority > 0"
        class="card-subline__chip"
        :title="t('settings.model.fallbackBadgeTitle')"
      >
        {{ t('settings.model.fallbackBadge', { priority: provider.fallbackPriority }) }}
      </span>
    </p>

    <!-- CREDENTIAL: the showcase. Inline API Key for the 90% case. -->
    <div class="cred-block">
      <!-- API-key flow (non-OAuth providers that need a key) -->
      <template v-if="provider.authType !== 'oauth' && provider.requireApiKey">
        <!-- no key set OR user clicked Change → input form -->
        <form
          v-if="!provider.apiKey || editing"
          class="cred-form"
          @submit.prevent="onSubmit"
        >
          <label class="cred-form__label" :for="`cred-${provider.id}`">
            {{ t('settings.model.inlineApiKeyTitle') }}
          </label>
          <div class="cred-form__row">
            <input
              :id="`cred-${provider.id}`"
              ref="inputRef"
              v-model="draft"
              type="password"
              class="cred-form__input"
              :placeholder="t('settings.model.inlineApiKeyPlaceholder')"
              :disabled="saving"
              autocomplete="off"
              spellcheck="false"
              @keydown.escape="onCancel"
            />
            <button
              class="mc-btn mc-btn--primary"
              type="submit"
              :disabled="saving || !draft.trim()"
            >
              {{ saving ? t('settings.model.inlineApiKeySaving') : t('common.save') }}
            </button>
            <button
              v-if="editing && provider.apiKey"
              class="mc-btn mc-btn--secondary"
              type="button"
              :disabled="saving"
              @click="onCancel"
            >
              {{ t('common.cancel') }}
            </button>
          </div>
        </form>
        <!-- key already set → masked display + Change -->
        <div v-else class="cred-set">
          <svg class="cred-set__check" width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="3" stroke-linecap="round" stroke-linejoin="round">
            <polyline points="20 6 9 17 4 12"/>
          </svg>
          <span class="cred-set__masked">{{ t('settings.model.inlineApiKeyMasked') }}</span>
          <button class="mc-btn mc-btn--ghost cred-set__change" type="button" @click="beginEdit">
            {{ t('settings.model.inlineApiKeyChange') }}
          </button>
        </div>
      </template>

      <!-- OAuth flow -->
      <template v-else-if="provider.authType === 'oauth'">
        <div class="cred-oauth">
          <span
            v-if="provider.oauthConnected"
            class="cred-oauth__badge cred-oauth__badge--ok"
          >
            {{ t('settings.model.oauthConnected') }}
          </span>
          <span v-else class="cred-oauth__badge cred-oauth__badge--off">
            {{ t('settings.model.oauthDisconnected') }}
          </span>
          <button
            v-if="!provider.oauthConnected"
            class="mc-btn mc-btn--primary cred-oauth__btn"
            type="button"
            @click="$emit('oauth-login', provider)"
          >
            {{ provider.id === 'anthropic-claude-code'
              ? t('settings.model.claudeCodeOauthDetect')
              : t('settings.model.oauthLogin') }}
          </button>
        </div>
      </template>

      <!-- Local providers / no-auth: just show base URL -->
      <template v-else>
        <div class="cred-info">
          <span class="cred-info__label">{{ t('settings.model.baseUrl') }}</span>
          <span class="cred-info__value mono">
            {{ provider.baseUrl || t('settings.model.notSet') }}
          </span>
        </div>
      </template>

      <!-- Connection-test feedback: lives under the credential it tested. -->
      <div
        v-if="connectionResults[provider.id]"
        class="cred-feedback"
        :class="connectionResults[provider.id].success ? 'cred-feedback--ok' : 'cred-feedback--err'"
      >
        <span v-if="connectionResults[provider.id].success">
          {{ t('settings.model.discovery.connectionOk') }} ·
          {{ t('settings.model.discovery.latency', { ms: connectionResults[provider.id].latencyMs }) }}
        </span>
        <span v-else>
          {{ t('settings.model.discovery.connectionFail') }}: {{ connectionResults[provider.id].errorMessage }}
        </span>
      </div>
    </div>

    <!-- SECONDARY ACTIONS -->
    <div class="card-actions">
      <button class="mc-btn mc-btn--secondary" @click="$emit('manage-models', provider)">
        {{ t('settings.model.actions.manageModels') }}
      </button>
      <button class="mc-btn mc-btn--secondary" @click="$emit('provider-settings', provider)">
        {{ t('settings.model.actions.providerSettings') }}
      </button>
      <button
        v-if="provider.supportConnectionCheck && provider.configured"
        class="mc-btn mc-btn--secondary"
        :class="{ 'card-btn--busy': connectionTestingId === provider.id }"
        :disabled="connectionTestingId === provider.id"
        @click="$emit('test-connection', provider)"
      >
        {{ connectionTestingId === provider.id
          ? t('settings.model.discovery.testing')
          : t('settings.model.discovery.testConnection') }}
      </button>
      <button
        v-if="provider.liveness === 'REMOVED' || provider.liveness === 'COOLDOWN'"
        class="mc-btn mc-btn--secondary"
        :class="{ 'card-btn--busy': reprobing }"
        :disabled="reprobing"
        @click="$emit('reprobe', provider)"
      >
        {{ reprobing
          ? t('settings.model.poolReprobing')
          : t('settings.model.poolReprobe') }}
      </button>
      <button
        v-if="provider.enabled"
        class="mc-btn mc-btn--secondary"
        @click="$emit('disable-provider', provider)"
      >
        {{ t('settings.model.disable') }}
      </button>
      <button
        v-if="provider.isCustom"
        class="mc-btn mc-btn--danger"
        @click="$emit('delete-provider', provider)"
      >
        {{ t('common.delete') }}
      </button>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import type { ProviderInfo } from '@/types'

const props = defineProps<{
  provider: ProviderInfo
  connectionTestingId: string | null
  connectionResults: Record<string, { success: boolean; latencyMs?: number; errorMessage?: string }>
  /** True while a manual reprobe is in flight for this provider. */
  reprobing?: boolean
  /** Provider id whose inline API key save is in flight (or null). */
  savingApiKeyId?: string | null
  isProviderActive: (provider: ProviderInfo) => boolean
  providerStatus: (provider: ProviderInfo) => { type: string; label: string }
  getProviderIcon: (id: string) => string
  onIconError: (e: Event) => void
}>()

const emit = defineEmits<{
  'manage-models': [provider: ProviderInfo]
  'provider-settings': [provider: ProviderInfo]
  'test-connection': [provider: ProviderInfo]
  'delete-provider': [provider: ProviderInfo]
  'disable-provider': [provider: ProviderInfo]
  'reprobe': [provider: ProviderInfo]
  'oauth-login': [provider: ProviderInfo]
  'save-api-key': [payload: { provider: ProviderInfo; apiKey: string }]
}>()

const { t } = useI18n()

const draft = ref('')
const editing = ref(false)
const inputRef = ref<HTMLInputElement | null>(null)

const saving = computed(() => props.savingApiKeyId === props.provider.id)

const totalModelCount = computed(() =>
  (props.provider.models?.length || 0) + (props.provider.extraModels?.length || 0)
)

/**
 * Single source of truth for the headline pill — collapses liveness + configured
 * + credential state into ONE label. Specifically: a missing credential always
 * wins, because that's the action the user needs to take next.
 */
const headlineStatus = computed(() => {
  const p = props.provider
  const credMissing =
    (p.authType === 'oauth' && !p.oauthConnected) ||
    (p.requireApiKey && !p.apiKey && p.authType !== 'oauth')
  if (credMissing) {
    return { tone: 'warn', label: t('settings.model.statusNotSet'), title: '', dot: false }
  }
  switch (p.liveness) {
    case 'LIVE':
      return { tone: 'ok', label: t('settings.model.statusReady'), title: '', dot: true }
    case 'COOLDOWN':
      return {
        tone: 'warn',
        label: t('settings.model.poolBadgeCooldown'),
        title: t('settings.model.poolBadgeCooldownTitle', {
          seconds: Math.max(1, Math.ceil((p.cooldownRemainingMs || 0) / 1000)),
        }),
        dot: true,
      }
    case 'REMOVED':
      return {
        tone: 'err',
        label: t('settings.model.livenessRemoved'),
        title: t('settings.model.poolBadgeRemovedTitle', {
          source: t('settings.model.poolSourceInitProbe'),
          message: p.unavailableReason || '—',
        }),
        dot: true,
      }
    case 'UNPROBED':
      return {
        tone: 'pending',
        label: t('settings.model.livenessUnprobed'),
        title: t('settings.model.livenessUnprobedTooltip'),
        dot: true,
      }
  }
  return {
    tone: p.available ? 'ok' : 'pending',
    label: props.providerStatus(p).label,
    title: '',
    dot: true,
  }
})

// When parent finishes saving (savingApiKeyId clears for our id), reset the
// editing state so the masked view comes back automatically.
watch(saving, (isSaving, wasSaving) => {
  if (wasSaving && !isSaving) {
    draft.value = ''
    editing.value = false
  }
})

function onSubmit() {
  const key = draft.value.trim()
  if (!key) return
  emit('save-api-key', { provider: props.provider, apiKey: key })
}

async function beginEdit() {
  editing.value = true
  draft.value = ''
  await nextTick()
  inputRef.value?.focus()
}

function onCancel() {
  if (saving.value) return
  draft.value = ''
  editing.value = false
}
</script>

<style scoped>
/*
 * Card root — the shell is provided by the parent's .provider-card wrapper.
 * This component owns the internal layout only. Active-state highlight
 * (the left rail) is the wrapper's job — see .provider-card--active in
 * index.vue.
 */
.card {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

/* HEADLINE */
.card-headline {
  display: flex;
  align-items: center;
  gap: 12px;
}
.card-headline__meta {
  flex: 1;
  min-width: 0;
}
.provider-name {
  margin: 0;
  font-size: 17px;
  font-weight: 600;
  letter-spacing: -0.01em;
  color: var(--mc-text-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.provider-id {
  margin: 2px 0 0;
  font-size: 12px;
  color: var(--mc-text-tertiary);
  font-family: var(--mc-font-mono);
}
/* 扁平图标底座：细边框 + 浅底，去掉渐变和投影。 */
.provider-icon-shell {
  width: 44px;
  height: 44px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
  padding: 8px;
  border-radius: var(--mc-radius-md);
  border: 1px solid var(--mc-border);
  background: var(--mc-bg-muted);
}
.provider-icon {
  width: 100%;
  height: 100%;
  object-fit: contain;
}

/* STATUS PILL — single source of truth, four tones */
.status-pill {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 10px;
  border-radius: var(--mc-radius-full);
  font-size: 11px;
  font-weight: 700;
  letter-spacing: 0.02em;
  text-transform: uppercase;
  cursor: help;
}
.status-pill__dot {
  display: inline-block;
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: currentColor;
}
.status-pill--ok {
  background: var(--mc-success-bg);
  color: var(--mc-success);
}
.status-pill--warn {
  background: var(--mc-warning-bg);
  color: var(--mc-warning);
}
.status-pill--err {
  background: var(--mc-danger-bg);
  color: var(--mc-danger);
}
.status-pill--pending {
  background: var(--mc-bg-muted);
  color: var(--mc-text-tertiary);
}
.status-pill--pending .status-pill__dot {
  animation: pill-pulse 1.6s ease-in-out infinite;
}
@keyframes pill-pulse {
  0%, 100% { opacity: 0.55; }
  50% { opacity: 1; }
}

/* SUBLINE */
.card-subline {
  margin: -4px 0 0;
  font-size: 13px;
  color: var(--mc-text-secondary);
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px;
}
.card-subline__active {
  color: var(--mc-primary);
  font-weight: 600;
}
.card-subline__chip {
  margin-left: 4px;
  display: inline-flex;
  align-items: center;
  padding: 2px 8px;
  border-radius: var(--mc-radius-full);
  background: var(--mc-bg-muted);
  color: var(--mc-text-secondary);
  font-size: 11px;
  font-weight: 600;
  cursor: help;
}

/* CRED BLOCK — the showcase */
.cred-block {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 14px;
  border-radius: var(--mc-radius-lg);
  background: var(--mc-bg-muted);
  border: 1px solid var(--mc-border-light);
}

/* form (key not set OR editing) */
.cred-form {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.cred-form__label {
  font-size: 12px;
  font-weight: 600;
  color: var(--mc-text-secondary);
  letter-spacing: -0.005em;
}
.cred-form__row {
  display: flex;
  gap: 8px;
  align-items: stretch;
  flex-wrap: wrap;
}
.cred-form__input {
  flex: 1;
  min-width: 0;
  border: 1px solid var(--mc-border);
  border-radius: var(--mc-radius-md);
  padding: 9px 12px;
  font-size: 14px;
  font-family: var(--mc-font-mono);
  background: var(--mc-card-bg);
  color: var(--mc-text-primary);
  transition: border-color 0.15s ease;
}
.cred-form__input:focus {
  border-color: var(--mc-primary);
}
.cred-form__input:focus-visible {
  outline: 2px solid var(--mc-primary);
  outline-offset: 2px;
}
.cred-form__input:disabled {
  opacity: 0.6;
  cursor: not-allowed;
}

/* set state (key already configured) */
.cred-set {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.cred-set__check {
  flex-shrink: 0;
  color: var(--mc-success);
}
.cred-set__masked {
  flex: 1;
  font-size: 13px;
  color: var(--mc-text-secondary);
  letter-spacing: 0.04em;
  font-family: var(--mc-font-mono);
}
.cred-set__change {
  flex-shrink: 0;
}

/* OAuth block */
.cred-oauth {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.cred-oauth__badge {
  display: inline-flex;
  align-items: center;
  padding: 4px 10px;
  border-radius: var(--mc-radius-sm);
  font-size: 12px;
  font-weight: 600;
}
.cred-oauth__badge--ok {
  background: var(--mc-success-bg);
  color: var(--mc-success);
}
.cred-oauth__badge--off {
  background: var(--mc-bg-sunken);
  color: var(--mc-text-tertiary);
}
.cred-oauth__btn {
  margin-left: auto;
}

/* Local providers / no-auth */
.cred-info {
  display: flex;
  justify-content: space-between;
  gap: 12px;
}
.cred-info__label {
  font-size: 13px;
  color: var(--mc-text-secondary);
}
.cred-info__value {
  font-size: 13px;
  color: var(--mc-text-primary);
  text-align: right;
  word-break: break-all;
}
.mono {
  font-family: var(--mc-font-mono);
}

/* Connection-test feedback */
.cred-feedback {
  padding: 8px 12px;
  border-radius: var(--mc-radius-sm);
  font-size: 12px;
  line-height: 1.5;
}
.cred-feedback--ok {
  background: var(--mc-success-bg);
  color: var(--mc-success);
}
.cred-feedback--err {
  background: var(--mc-danger-bg);
  color: var(--mc-danger);
}

/* SECONDARY ACTIONS */
.card-actions {
  display: flex;
  gap: 8px;
  flex-wrap: wrap;
}
.card-actions .mc-btn {
  min-height: 32px;
  padding: 0 12px;
  font-size: 13px;
}
.card-btn--busy {
  opacity: 0.6;
  cursor: wait;
}
</style>
