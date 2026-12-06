<template>
  <div class="lp">
    <!-- ══ LEFT: Brand Panel (≥1024px) ══ -->
    <aside class="lp-brand">
      <!-- Decorative background circles -->
      <div class="lp-brand__deco" aria-hidden="true">
        <span class="lp-brand__ring lp-brand__ring--1"></span>
        <span class="lp-brand__ring lp-brand__ring--2"></span>
        <span class="lp-brand__ring lp-brand__ring--3"></span>
      </div>

      <div class="lp-brand__inner">
        <!-- Top: Logo + Wordmark -->
        <div class="lp-brand__top">
          <img class="lp-brand__logo-img" src="/logo/aiworker_wordmark_white.png" alt="AIWorker" />
        </div>

        <!-- Middle: Hero copy -->
        <div class="lp-brand__hero">
          <h1 class="lp-brand__title">
            {{ t('login.brandTitle1') }}<br />
            <span class="lp-brand__accent">{{ t('login.brandTitle2') }}</span>
          </h1>
          <p class="lp-brand__desc">
            {{ t('login.brandDesc1') }}<br />
            {{ t('login.brandDesc2') }}
          </p>
        </div>

        <!-- Bottom: Feature chips -->
        <ul class="lp-brand__chips">
          <li class="lp-brand__chip">
            <span class="lp-brand__chip-dot"></span>
            {{ t('login.chipAgents') }}
          </li>
          <li class="lp-brand__chip">
            <span class="lp-brand__chip-dot"></span>
            {{ t('login.chipWiki') }}
          </li>
          <li class="lp-brand__chip">
            <span class="lp-brand__chip-dot"></span>
            {{ t('login.chipChannels') }}
          </li>
          <li class="lp-brand__chip">
            <span class="lp-brand__chip-dot"></span>
            {{ t('login.chipSkills') }}
          </li>
        </ul>
      </div>
    </aside>


    <!-- ══ RIGHT: Login Form ══ -->
    <main class="lp-form">
      <!-- Mobile logo (shown only on small screens) -->
      <div class="lp-mobile-logo">
        <img class="lp-mobile-logo__img" src="/logo/aiworker_wordmark_black.png" alt="AIWorker" />
      </div>

      <div class="lp-card">
        <!-- Card header -->
        <div class="lp-card__header">
          <img class="lp-card__wordmark-img" src="/logo/aiworker_wordmark_black.png" alt="AIWorker" />
          <p class="lp-card__subtitle">{{ t('login.cardWelcome') }}</p>
        </div>

        <!-- Form -->
        <form class="lp-card__form" @submit.prevent="handleLogin">
          <!-- Username -->
          <div class="lp-field">
            <label class="lp-field__label" for="username">{{ t('login.fields.username') }}</label>
            <div class="lp-field__wrap">
              <span class="lp-field__icon">
                <svg width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" viewBox="0 0 24 24">
                  <circle cx="12" cy="8" r="4"/>
                  <path d="M4 21c0-4 3.6-7 8-7s8 3 8 7"/>
                </svg>
              </span>
              <input
                v-model="form.username"
                type="text"
                class="lp-field__input"
                :placeholder="t('login.placeholders.username')"
                autocomplete="username"
                required
              />
            </div>
          </div>

          <!-- Password -->
          <div class="lp-field">
            <label class="lp-field__label" for="password">{{ t('login.fields.password') }}</label>
            <div class="lp-field__wrap">
              <span class="lp-field__icon">
                <svg width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" viewBox="0 0 24 24">
                  <rect x="5" y="11" width="14" height="9" rx="2"/>
                  <path d="M8 11V7a4 4 0 0 1 8 0v4"/>
                </svg>
              </span>
              <input
                v-model="form.password"
                :type="showPassword ? 'text' : 'password'"
                class="lp-field__input lp-field__input--peek"
                :placeholder="t('login.placeholders.password')"
                autocomplete="current-password"
                required
              />
              <button type="button" class="lp-field__peek" @click="showPassword = !showPassword" :aria-label="showPassword ? t('login.hidePassword') : t('login.showPassword')">
                <svg v-if="!showPassword" width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" viewBox="0 0 24 24">
                  <path d="M1 12s4-8 11-8 11 8 11 8-4 8-11 8-11-8-11-8z"/>
                  <circle cx="12" cy="12" r="3"/>
                </svg>
                <svg v-else width="16" height="16" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" viewBox="0 0 24 24">
                  <path d="M17.94 17.94A10.07 10.07 0 0 1 12 20c-7 0-11-8-11-8a18.45 18.45 0 0 1 5.06-5.94M9.9 4.24A9.12 9.12 0 0 1 12 4c7 0 11 8 11 8a18.5 18.5 0 0 1-2.16 3.19m-6.72-1.07a3 3 0 1 1-4.24-4.24"/>
                  <line x1="1" y1="1" x2="23" y2="23"/>
                </svg>
              </button>
            </div>
          </div>

          <!-- Error -->
          <div v-if="errorMsg" class="lp-card__error">{{ errorMsg }}</div>

          <!-- Remember me + Forgot password -->
          <div class="lp-card__meta">
            <label class="lp-check">
              <input type="checkbox" class="lp-check__box" />
              <span class="lp-check__label">{{ t('login.rememberMe') }}</span>
            </label>
            <a href="#" class="lp-card__forgot">{{ t('login.forgotPassword') }}</a>
          </div>

          <!-- Submit -->
          <button type="submit" class="lp-card__submit" :class="{ 'lp-card__submit--busy': loading }" :disabled="loading">
            <template v-if="!loading">{{ t('login.signIn') }}</template>
            <span v-else class="lp-spinner" aria-hidden="true"></span>
          </button>
        </form>

        <!-- Divider -->
        <div class="lp-card__divider">
          <span>{{ t('login.otherWays') }}</span>
        </div>

        <!-- SSO -->
        <template v-if="ssoProviders.length > 0">
          <div class="lp-card__sso">
            <button v-for="p in ssoProviders" :key="p.id" type="button" class="lp-sso-btn" :disabled="loading" @click="handleSsoLogin(p.id)">
              {{ t('login.ssoLogin', { provider: p.displayName }) }}
            </button>
          </div>
        </template>

        <!-- SSO bind dialog -->
        <div v-if="bindDialog.visible" class="lp-bind">
          <h3 class="lp-bind__title">{{ t('login.bindTitle', { provider: bindDialog.provider }) }}</h3>
          <p class="lp-bind__desc">{{ t('login.bindDesc') }}</p>
          <div class="lp-field">
            <input v-model="bindDialog.username" type="text" class="lp-field__input" :placeholder="t('login.bindUsername')" autocomplete="username" />
          </div>
          <div class="lp-field">
            <input v-model="bindDialog.password" type="password" class="lp-field__input" :placeholder="t('login.bindPassword')" autocomplete="current-password" />
          </div>
          <div v-if="bindDialog.error" class="lp-card__error">{{ bindDialog.error }}</div>
          <div class="lp-bind__actions">
            <button class="lp-card__submit lp-card__submit--sm" :disabled="loading" @click="handleBind">{{ t('login.bindSubmit') }}</button>
            <button type="button" class="lp-bind__cancel" @click="cancelBind">{{ t('login.cancel') }}</button>
          </div>
        </div>

        <!-- Default credentials hint -->
        <p v-if="defaultCredentials" class="lp-card__hint">
          {{ t('login.hint', { username: defaultCredentials.username, password: defaultCredentials.password }) }}
        </p>
      </div>
    </main>
  </div>
</template>

<script setup lang="ts">
import { STORAGE_KEYS } from '@/utils/storageKeys'
import { reactive, ref, onMounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { authApi, ssoApi } from '@/api/index'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'
import { useSystemSettingsStore } from '@/stores/useSystemSettingsStore'

interface SsoProvider { id: string; displayName: string }

const router = useRouter()
const route = useRoute()
const { t } = useI18n()
const defaultCredentials = import.meta.env.DEV
  ? { username: 'admin', password: 'admin123' }
  : null
const workspaceStore = useWorkspaceStore()
const systemSettingsStore = useSystemSettingsStore()
const loading = ref(false)
const showPassword = ref(false)
const errorMsg = ref('')
const form = reactive({ username: '', password: '' })
const ssoProviders = ref<SsoProvider[]>([])
const bindDialog = reactive({
  visible: false,
  bindToken: '',
  provider: '',
  username: '',
  password: '',
  error: '',
})

onMounted(async () => {
  try {
    const res: any = await ssoApi.providers()
    ssoProviders.value = (res.data || res) as SsoProvider[]
  } catch { /* SSO not enabled */ }
  const query = route.query
  if (query.sso === 'callback' && query.code && query.provider) {
    await handleSsoCallback(String(query.provider), String(query.code), String(query.state || ''))
  }
})

async function applyLogin(data: {
  token: string
  id: string | number
  username: string
  role: string
  nickname?: string
  avatar?: string
}) {
  localStorage.setItem(STORAGE_KEYS.token, data.token)
  if (data.id !== undefined && data.id !== null && String(data.id).trim() !== '') {
    localStorage.setItem(STORAGE_KEYS.userId, String(data.id))
  } else {
    // Never invent an id: a missing id means the login payload is incomplete,
    // and stamping '1' would silently attribute later writes to user #1.
    localStorage.removeItem(STORAGE_KEYS.userId)
  }
  localStorage.setItem(STORAGE_KEYS.username, data.username)
  localStorage.setItem(STORAGE_KEYS.nickname, data.nickname || '')
  localStorage.setItem(STORAGE_KEYS.role, data.role || 'user')
  localStorage.setItem(STORAGE_KEYS.avatar, data.avatar || '')
  systemSettingsStore.load()
  try { await workspaceStore.fetchWorkspaces() } catch { /* ok */ }
  const target = workspaceStore.can('view:dashboard') ? '/dashboard' : '/chat'
  router.push(target)
}
async function handleLogin() {
  if (!form.username || !form.password) return
  loading.value = true
  errorMsg.value = ''
  try {
    const res: any = await authApi.login(form)
    const data = res.data || res
    await applyLogin(data)
  } catch (e: any) {
    errorMsg.value = typeof e === 'string' ? e : t('login.failed')
  } finally { loading.value = false }
}
async function handleSsoLogin(providerId: string) {
  loading.value = true
  errorMsg.value = ''
  try {
    const res: any = await ssoApi.authorize(providerId)
    const data = res.data || res
    if (data.authorizeUrl) window.location.href = data.authorizeUrl
  } catch (e: any) {
    errorMsg.value = typeof e === 'string' ? e : t('login.ssoAuthFailed')
    loading.value = false
  }
}
async function handleSsoCallback(provider: string, code: string, state: string) {
  loading.value = true
  errorMsg.value = ''
  try {
    const res: any = await ssoApi.callback(provider, code, state)
    const data = res.data || res
    if (data.bindRequired) {
      bindDialog.visible = true
      bindDialog.bindToken = data.bindToken || ''
      bindDialog.provider = data.provider || provider
      bindDialog.error = ''
      return
    }
    await applyLogin(data.loginResponse)
    router.replace({ path: '/login' })
  } catch (e: any) {
    errorMsg.value = typeof e === 'string' ? e : t('login.ssoLoginFailed')
  } finally { loading.value = false }
}
async function handleBind() {
  if (!bindDialog.username || !bindDialog.password) return
  loading.value = true
  bindDialog.error = ''
  try {
    const res: any = await ssoApi.bind(bindDialog.bindToken, bindDialog.username, bindDialog.password)
    const data = res.data || res
    bindDialog.visible = false
    await applyLogin(data)
  } catch (e: any) {
    bindDialog.error = typeof e === 'string' ? e : t('login.bindFailed')
  } finally { loading.value = false }
}
function cancelBind() {
  bindDialog.visible = false
  bindDialog.bindToken = ''
  bindDialog.username = ''
  bindDialog.password = ''
  bindDialog.error = ''
}
</script>

<style scoped>
/* ═══════════════════════════════════════════
   Layout
   ═══════════════════════════════════════════ */
.lp {
  min-height: 100vh;
  display: flex;
  align-items: stretch;
}

/* ═══════════════════════════════════════════
   Brand Panel — matches reference HTML exactly
   ═══════════════════════════════════════════ */
.lp-brand {
  display: none;
  width: 62%;
  flex-shrink: 0;
  background: var(--login-lp-brand-bg);
  position: relative;
  overflow: hidden;
}

/* Decorative rings */
.lp-brand__deco {
  position: absolute;
  inset: 0;
  pointer-events: none;
  overflow: hidden;
}
.lp-brand__ring {
  position: absolute;
  border-radius: 50%;
  border: 1.5px solid var(--login-lp-brand-ring-border);
}
.lp-brand__ring--1 {
  width: 520px; height: 520px;
  top: -130px; left: -130px;
}
.lp-brand__ring--2 {
  width: 680px; height: 680px;
  top: 50%; right: -200px;
  transform: translateY(-50%);
}
.lp-brand__ring--3 {
  width: 320px; height: 320px;
  bottom: -60px; left: 22%;
}

/* Inner */
.lp-brand__inner {
  position: relative;
  z-index: 1;
  display: flex;
  flex-direction: column;
  justify-content: space-between;
  height: 100%;
  padding: 48px 56px;
}

/* Top row: Logo + Wordmark */
.lp-brand__top {
  display: flex;
  align-items: center;
  gap: 14px;
}
.lp-brand__logo-img {
  height: 34px;
  width: auto;
  display: block;
}

.lp-brand__logo {
  width: 48px;
  height: 48px;
  border-radius: 14px;
  background: var(--login-lp-brand-logo-bg);
  backdrop-filter: blur(6px);
  border: 1px solid var(--login-lp-brand-logo-border);
  display: flex;
  align-items: center;
  justify-content: center;
  flex-shrink: 0;
}
.lp-brand__logo img {
  width: 28px;
  height: 28px;
  object-fit: contain;
  opacity: 0.92;
}
.lp-brand__wordmark {
  font-size: 22px;
  font-weight: 600;
  color: var(--login-lp-brand-wordmark-text);
  letter-spacing: 0.01em;
  line-height: 1;
}
.lp-brand__accent {
  color: var(--login-lp-brand-accent-text);
}
.lp-mobile-logo__img {
  height: 30px;
  width: auto;
  display: block;
}

/* Hero */
.lp-brand__title {
  font-size: 40px;
  font-weight: 800;
  color: var(--login-lp-brand-title-text);
  letter-spacing: -0.04em;
  line-height: 1.15;
  margin: 0 0 16px;
  max-width: 480px;
}
.lp-brand__desc {
  font-size: 15px;
  font-weight: 400;
  color: var(--login-lp-brand-desc-text);
  line-height: 1.7;
  margin: 0 0 36px;
  max-width: 480px;
}

/* Feature chips */
.lp-brand__chips {
  list-style: none;
  display: flex;
  flex-wrap: wrap;
  gap: 10px;
  padding: 0;
  margin: 0;
}
.lp-brand__chip {
  display: inline-flex;
  align-items: center;
  gap: 7px;
  font-size: 13px;
  font-weight: 500;
  color: var(--login-lp-brand-chip-text);
  background: var(--login-lp-brand-chip-bg);
  border: 1px solid var(--login-lp-brand-chip-border);
  border-radius: 100px;
  padding: 6px 15px;
  line-height: 1.4;
}
.lp-brand__chip-dot {
  width: 6px;
  height: 6px;
  border-radius: 50%;
  background: var(--login-lp-brand-chip-dot-bg);
  flex-shrink: 0;
}


/* ═══════════════════════════════════════════
   Form Panel
   ═══════════════════════════════════════════ */
.lp-form {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--mc-bg);
  padding: 32px 24px;
}

/* Mobile logo (above card on small screens) */
.lp-mobile-logo {
  display: none;
  position: absolute;
  top: 24px;
  left: 24px;
  align-items: center;
  gap: 10px;
}
.lp-mobile-logo__icon {
  width: 36px;
  height: 36px;
  border-radius: 10px;
  background: var(--mc-primary);
  display: flex;
  align-items: center;
  justify-content: center;
}
.lp-mobile-logo__icon img {
  width: 20px;
  height: 20px;
  object-fit: contain;
}
.lp-mobile-logo__text {
  font-size: 17px;
  font-weight: 600;
  color: var(--mc-text-primary);
  letter-spacing: -0.01em;
}
.lp-mobile-logo__accent {
  color: var(--mc-primary);
}


/* ═══════════════════════════════════════════
   Card — exact match to reference
   ═══════════════════════════════════════════ */
.lp-card {
  width: 100%;
  max-width: 400px;
  background: var(--mc-card-bg);
  border: 1px solid var(--mc-border-light);
  border-radius: 14px;
  box-shadow: var(--mc-shadow-soft);
  padding: 32px;
}

/* Card header */
.lp-card__header {
  margin-bottom: 32px;
  text-align: center;
}
.lp-card__wordmark {
  font-size: 22px;
  font-weight: 800;
  color: var(--mc-text-primary);
  letter-spacing: -0.03em;
  line-height: 1;
  display: block;
  margin-bottom: 8px;
}
.lp-card__accent {
  color: var(--mc-primary);
}
.lp-card__wordmark-img {
  height: 24px;
  width: auto;
  display: block;
  margin: 0 auto 6px;
}
.lp-card__subtitle {
  font-size: 14px;
  font-weight: 400;
  color: var(--mc-text-secondary);
  line-height: 1.5;
  margin: 0;
}

/* Form */
.lp-card__form {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

/* Field */
.lp-field {}
.lp-field__label {
  display: block;
  font-size: 13px;
  font-weight: 500;
  color: var(--mc-text-secondary);
  margin-bottom: 6px;
  letter-spacing: 0.01em;
}
.lp-field__wrap {
  position: relative;
  display: flex;
  align-items: center;
}
.lp-field__icon {
  position: absolute;
  left: 12px;
  color: var(--mc-text-tertiary);
  pointer-events: none;
}
.lp-field__input {
  width: 100%;
  height: 42px;
  padding: 0 14px 0 38px;
  background: var(--mc-card-bg);
  border: 1px solid var(--mc-border);
  border-radius: 8px;
  font-size: 14px;
  color: var(--mc-text-primary);
  outline: none;
  transition: border-color 150ms, box-shadow 150ms;
}
.lp-field__input::placeholder {
  color: var(--mc-border-strong);
}
.lp-field__input:focus {
  border-color: var(--mc-primary);
  box-shadow: 0 0 0 3px var(--login-lp-field-input-focus-shadow);
}
.lp-field__input--peek {
  padding-right: 42px;
}
.lp-field__peek {
  position: absolute;
  right: 10px;
  display: flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  border: none;
  background: none;
  color: var(--mc-text-tertiary);
  cursor: pointer;
  border-radius: 4px;
  transition: color 150ms;
  padding: 0;
}
.lp-field__peek:hover {
  color: var(--mc-text-secondary);
}

/* Error */
.lp-card__error {
  padding: 10px 14px;
  background: var(--mc-danger-bg);
  border: 1px solid var(--mc-danger-border);
  border-radius: 8px;
  font-size: 13px;
  color: var(--mc-danger);
  line-height: 1.45;
}

/* Meta row: remember me + forgot */
.lp-card__meta {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.lp-check {
  display: flex;
  align-items: center;
  gap: 8px;
  cursor: pointer;
}
.lp-check__box {
  width: 16px;
  height: 16px;
  border: 2px solid var(--mc-border);
  border-radius: 4px;
  cursor: pointer;
  accent-color: var(--mc-primary);
  transition: border-color 150ms;
}
.lp-check__box:hover {
  border-color: var(--mc-primary);
}
.lp-check__label {
  font-size: 13px;
  color: var(--mc-text-secondary);
  line-height: 1;
}
.lp-card__forgot {
  font-size: 13px;
  color: var(--mc-primary);
  text-decoration: none;
  line-height: 1;
  transition: color 150ms;
}
.lp-card__forgot:hover {
  color: var(--mc-primary-hover);
}

/* Submit — matches reference gradient + hover */
.lp-card__submit {
  width: 100%;
  height: 44px;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--mc-primary);
  color: var(--login-lp-card-submit-text);
  border: none;
  border-radius: 8px;
  font-size: 14px;
  font-weight: 600;
  letter-spacing: 0.02em;
  cursor: pointer;
  transition: background 150ms, opacity 150ms, transform 150ms;
  margin-top: 4px;
}
.lp-card__submit:hover:not(:disabled) {
  background: var(--mc-primary-hover);
}
.lp-card__submit:active:not(:disabled) {
  background: var(--mc-primary-hover);
  transform: scale(0.98);
}
.lp-card__submit:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}
.lp-card__submit--busy {
  pointer-events: none;
}
.lp-card__submit--sm {
  height: 38px;
  font-size: 13px;
}

.lp-spinner {
  width: 16px;
  height: 16px;
  border: 2px solid var(--login-lp-spinner-border);
  border-top-color: var(--login-lp-spinner-border-2);
  border-radius: 50%;
  animation: lp-spin 0.7s linear infinite;
}
@keyframes lp-spin { to { transform: rotate(360deg); } }

/* Divider */
.lp-card__divider {
  display: flex;
  align-items: center;
  gap: 12px;
  margin: 4px 0 16px;
}
.lp-card__divider::before,
.lp-card__divider::after {
  content: '';
  flex: 1;
  height: 1px;
  background: var(--mc-border-light);
}
.lp-card__divider span {
  font-size: 12px;
  color: var(--mc-text-tertiary);
  white-space: nowrap;
}

/* SSO buttons */
.lp-card__sso {
  display: flex;
  gap: 10px;
}
.lp-sso-btn {
  flex: 1;
  height: 38px;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 6px;
  background: var(--mc-card-bg);
  color: var(--mc-text-secondary);
  border: 1px solid var(--mc-border);
  border-radius: 8px;
  font-size: 13px;
  font-weight: 500;
  cursor: pointer;
  transition: border-color 150ms, color 150ms, background 150ms;
}
.lp-sso-btn:hover:not(:disabled) {
  border-color: var(--mc-primary);
  color: var(--mc-primary);
  background: var(--mc-primary-bg);
}
.lp-sso-btn:disabled {
  opacity: 0.55;
  cursor: not-allowed;
}

/* Bind dialog */
.lp-bind {
  margin-top: 16px;
  padding: 20px;
  background: var(--mc-bg-muted);
  border: 1px solid var(--mc-border-light);
  border-radius: 12px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.lp-bind__title {
  font-size: 14px;
  font-weight: 600;
  color: var(--mc-text-primary);
  margin: 0;
}
.lp-bind__desc {
  font-size: 13px;
  color: var(--mc-text-secondary);
  margin: -8px 0 0;
}
.lp-bind__actions {
  display: flex;
  gap: 10px;
}
.lp-bind__cancel {
  flex: 1;
  height: 38px;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--mc-card-bg);
  border: 1px solid var(--mc-border);
  border-radius: 8px;
  color: var(--mc-text-secondary);
  font-size: 13px;
  cursor: pointer;
  transition: border-color 150ms, color 150ms;
}
.lp-bind__cancel:hover {
  border-color: var(--mc-text-tertiary);
  color: var(--mc-text-primary);
}

/* Hint */
.lp-card__hint {
  margin: 20px 0 0;
  text-align: center;
  font-size: 12px;
  color: var(--mc-text-tertiary);
  line-height: 1.6;
}
.lp-card__hint code {
  background: var(--mc-bg-muted);
  padding: 2px 7px;
  border-radius: 4px;
  font-size: 12px;
  color: var(--mc-text-secondary);
  border: 1px solid var(--mc-border-light);
}


/* ═══════════════════════════════════════════
   Dark Mode
   ═══════════════════════════════════════════
   登录页其余部分已全部改用 --mc-* 令牌，主题切换由 main.css 的 html.dark
   自动完成，这里不再需要第二套hex。
   只保留品牌面板的深蓝底色 —— 它刻意是固定色（浅色 #1e40af / 深色 #0f1b3d），
   不跟随令牌，否则主题一翻就丢掉「深蓝品牌面板」这个设计意图。 */
html.dark .lp-brand {
  background: var(--login-lp-brand-bg);
}


/* ═══════════════════════════════════════════
   Responsive
   ═══════════════════════════════════════════ */
@media (min-width: 1024px) {
  .lp-brand { display: flex; }
}
@media (max-width: 1023px) {
  .lp-brand { display: none; }
  .lp-mobile-logo { display: flex; }
  .lp-card { padding: 32px 24px 24px; }
  .lp-card__header { margin-bottom: 24px; }
}
@media (max-width: 480px) {
  .lp-form { padding: 16px 12px; }
  .lp-card { padding: 24px 16px 20px; }
  .lp-card__wordmark { font-size: 19px; }
}
</style>