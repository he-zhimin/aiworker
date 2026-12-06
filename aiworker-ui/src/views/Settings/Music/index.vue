<template>
  <div class="settings-section">
    <div class="mc-page-header">
      <div>
        <h2 class="mc-page-title">{{ t('settings.musicTitle') }}</h2>
        <p class="mc-page-desc">{{ t('settings.musicDesc') }}</p>
      </div>
    </div>

    <div class="settings-card mc-surface-card">
      <div class="setting-item">
        <div class="setting-info">
          <div class="setting-label">{{ t('settings.fields.musicEnabled') }}</div>
          <div class="setting-hint">{{ t('settings.hints.musicEnabled') }}</div>
        </div>
        <div class="setting-control">
          <label class="toggle-switch">
            <input v-model="settings.musicEnabled" type="checkbox" />
            <span class="toggle-slider"></span>
          </label>
        </div>
      </div>

      <div class="setting-item">
        <div class="setting-info">
          <div class="setting-label">{{ t('settings.fields.musicProvider') }}</div>
          <div class="setting-hint">{{ t('settings.hints.musicProvider') }}</div>
        </div>
        <div class="setting-control">
          <select v-model="settings.musicProvider" class="form-input" :disabled="!settings.musicEnabled">
            <option value="auto">{{ t('settings.musicProviderOptions.auto') }}</option>
            <option value="google-lyria">Google Lyria</option>
            <option value="minimax">MiniMax Music</option>
          </select>
        </div>
      </div>

      <div class="setting-item">
        <div class="setting-info">
          <div class="setting-label">{{ t('settings.fields.musicFallbackEnabled') }}</div>
          <div class="setting-hint">{{ t('settings.hints.musicFallbackEnabled') }}</div>
        </div>
        <div class="setting-control">
          <label class="toggle-switch">
            <input v-model="settings.musicFallbackEnabled" type="checkbox" :disabled="!settings.musicEnabled" />
            <span class="toggle-slider"></span>
          </label>
        </div>
      </div>
    </div>

    <template v-if="settings.musicEnabled">
      <div class="provider-section">
        <div class="provider-header">
          <span class="provider-name">Google Lyria</span>
          <span class="provider-tag">{{ t('settings.musicProviderTags.reuseLlmKey') }}</span>
        </div>
        <div class="settings-card mc-surface-card"><div class="setting-item"><div class="setting-info"><div class="setting-hint">{{ t('settings.hints.googleLyriaInfo') }}</div></div></div></div>
      </div>
      <div class="provider-section">
        <div class="provider-header">
          <span class="provider-name">MiniMax Music</span>
          <span class="provider-tag">{{ t('settings.musicProviderTags.sharedWithVideo') }}</span>
        </div>
        <div class="settings-card mc-surface-card"><div class="setting-item"><div class="setting-info"><div class="setting-hint">{{ t('settings.hints.minimaxMusicInfo') }}</div></div></div></div>
      </div>
    </template>

    <div class="save-bar">
      <button class="mc-btn mc-btn--secondary" @click="loadSettings">{{ t('common.reset') }}</button>
      <button class="mc-btn mc-btn--primary" @click="onSaveSettings">{{ t('settings.actions.saveSystem') }}</button>
    </div>
    <div v-if="savedTip" class="save-tip">{{ savedTip }}</div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { settingsApi } from '@/api'

const { t } = useI18n()
const savedTip = ref('')
const settings = reactive({ musicEnabled: false, musicProvider: 'auto', musicFallbackEnabled: true })

onMounted(() => loadSettings())

async function loadSettings() {
  const res: any = await settingsApi.get()
  const d = res.data || {}
  settings.musicEnabled = d.musicEnabled ?? false
  settings.musicProvider = d.musicProvider ?? 'auto'
  settings.musicFallbackEnabled = d.musicFallbackEnabled ?? true
}

async function onSaveSettings() {
  await settingsApi.update({ musicEnabled: settings.musicEnabled, musicProvider: settings.musicProvider, musicFallbackEnabled: settings.musicFallbackEnabled })
  await loadSettings()
  savedTip.value = t('settings.messages.saveSuccess')
  setTimeout(() => { savedTip.value = '' }, 2500)
}
</script>

<style scoped>
.settings-section { width: 100%; }
.settings-card { width: 100%; padding: 18px; }
/* 静态配置卡不使用悬浮抬升，保持细边框白卡语言。 */
.settings-card:hover { box-shadow: var(--mc-shadow-soft); }
.setting-item { display: flex; justify-content: space-between; gap: 20px; padding: 16px 0; border-bottom: 1px solid var(--mc-border-light); }
.setting-item:last-child { border-bottom: none; }
.setting-info { flex: 1; }
.setting-label { font-size: 15px; font-weight: 600; color: var(--mc-text-primary); margin-bottom: 4px; }
.setting-hint { font-size: 13px; color: var(--mc-text-secondary); }
.setting-control { width: 220px; display: flex; align-items: center; justify-content: flex-end; }
.form-input { width: 100%; border: 1px solid var(--mc-border); border-radius: var(--mc-radius-md); padding: 10px 12px; font-size: 14px; background: var(--mc-card-bg); color: var(--mc-text-primary); }
.form-input:focus { border-color: var(--mc-primary); }
.form-input:focus-visible { outline: 2px solid var(--mc-primary); outline-offset: 2px; }
.form-input:disabled { opacity: 0.5; cursor: not-allowed; }
.toggle-switch { position: relative; display: inline-flex; width: 44px; height: 24px; }
.toggle-switch input { opacity: 0; width: 0; height: 0; }
.toggle-slider { position: absolute; inset: 0; cursor: pointer; background: var(--mc-border-strong); border-radius: var(--mc-radius-full); transition: 0.2s; }
.toggle-slider::before { content: ''; position: absolute; width: 18px; height: 18px; left: 3px; top: 3px; background: var(--mc-card-bg); border-radius: 50%; transition: 0.2s; }
.toggle-switch input:checked + .toggle-slider { background: var(--mc-primary); }
.toggle-switch input:checked + .toggle-slider::before { transform: translateX(20px); }
.toggle-switch input:focus-visible + .toggle-slider { outline: 2px solid var(--mc-primary); outline-offset: 2px; }
.toggle-switch input:disabled + .toggle-slider { opacity: 0.5; cursor: not-allowed; }
.provider-section { margin-top: 24px; }
.provider-header { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin-bottom: 12px; }
.provider-name { font-size: 16px; font-weight: 600; color: var(--mc-text-primary); }
.provider-tag { font-size: 12px; padding: 2px 8px; border-radius: var(--mc-radius-sm); background: var(--mc-bg-muted); color: var(--mc-text-secondary); }
.save-bar { display: flex; justify-content: flex-end; gap: 8px; margin-top: 20px; }
.save-tip { position: fixed; right: 24px; bottom: 24px; background: var(--mc-text-primary); color: var(--mc-text-inverse); padding: 10px 14px; border-radius: var(--mc-radius-md); box-shadow: var(--mc-shadow-strong); }
</style>
