<template>
  <div class="settings-section tts-section">
    <div class="mc-page-header">
      <div>
        <h2 class="mc-page-title">{{ t('settings.ttsTitle') }}</h2>
        <p class="mc-page-desc">{{ t('settings.ttsDesc') }}</p>
      </div>
    </div>

    <div class="settings-card mc-surface-card">
      <!-- 总开关 -->
      <div class="setting-item">
        <div class="setting-info">
          <div class="setting-label">{{ t('settings.fields.ttsEnabled') }}</div>
          <div class="setting-hint">{{ t('settings.hints.ttsEnabled') }}</div>
        </div>
        <div class="setting-control">
          <label class="toggle-switch">
            <input v-model="settings.ttsEnabled" type="checkbox" />
            <span class="toggle-slider"></span>
          </label>
        </div>
      </div>

      <!-- 首选 Provider -->
      <div class="setting-item">
        <div class="setting-info">
          <div class="setting-label">{{ t('settings.fields.ttsProvider') }}</div>
          <div class="setting-hint">{{ t('settings.hints.ttsProvider') }}</div>
        </div>
        <div class="setting-control">
          <select v-model="settings.ttsProvider" class="form-input" :disabled="!settings.ttsEnabled">
            <option value="auto">{{ t('settings.ttsProviderOptions.auto') }}</option>
            <option value="edge-tts">Edge TTS ({{ t('settings.ttsProviderTags.free') }})</option>
            <option value="dashscope">DashScope (CosyVoice)</option>
            <option value="openai">OpenAI TTS</option>
          </select>
        </div>
      </div>

      <!-- Fallback 开关 -->
      <div class="setting-item">
        <div class="setting-info">
          <div class="setting-label">{{ t('settings.fields.ttsFallbackEnabled') }}</div>
          <div class="setting-hint">{{ t('settings.hints.ttsFallbackEnabled') }}</div>
        </div>
        <div class="setting-control">
          <label class="toggle-switch">
            <input v-model="settings.ttsFallbackEnabled" type="checkbox" :disabled="!settings.ttsEnabled" />
            <span class="toggle-slider"></span>
          </label>
        </div>
      </div>

      <!-- 自动模式 -->
      <div class="setting-item">
        <div class="setting-info">
          <div class="setting-label">{{ t('settings.fields.ttsAutoMode') }}</div>
          <div class="setting-hint">{{ t('settings.hints.ttsAutoMode') }}</div>
        </div>
        <div class="setting-control">
          <select v-model="settings.ttsAutoMode" class="form-input" :disabled="!settings.ttsEnabled">
            <option value="off">{{ t('settings.ttsAutoModeOptions.off') }}</option>
            <option value="always">{{ t('settings.ttsAutoModeOptions.always') }}</option>
          </select>
        </div>
      </div>

      <!-- 语速 -->
      <div class="setting-item">
        <div class="setting-info">
          <div class="setting-label">{{ t('settings.fields.ttsSpeed') }}</div>
          <div class="setting-hint">{{ t('settings.hints.ttsSpeed') }}</div>
        </div>
        <div class="setting-control speed-control">
          <input
            v-model.number="settings.ttsSpeed"
            type="range"
            min="0.5"
            max="2.0"
            step="0.1"
            :disabled="!settings.ttsEnabled"
            class="speed-slider"
          />
          <span class="speed-value">{{ settings.ttsSpeed?.toFixed(1) }}x</span>
        </div>
      </div>
    </div>

    <!-- Provider 说明 -->
    <template v-if="settings.ttsEnabled">
      <div class="provider-section">
        <div class="provider-header">
          <span class="provider-name">Edge TTS</span>
          <span class="provider-tag tag-free">{{ t('settings.ttsProviderTags.free') }}</span>
          <span class="provider-tag">{{ t('settings.ttsProviderTags.noKeyNeeded') }}</span>
        </div>
        <div class="settings-card mc-surface-card">
          <div class="setting-item">
            <div class="setting-info">
              <div class="setting-hint">{{ t('settings.hints.edgeTtsInfo') }}</div>
            </div>
          </div>
        </div>
      </div>

      <div class="provider-section">
        <div class="provider-header">
          <span class="provider-name">DashScope (CosyVoice)</span>
          <span class="provider-tag">{{ t('settings.ttsProviderTags.reuseLlmKey') }}</span>
        </div>
        <div class="settings-card mc-surface-card">
          <div class="setting-item">
            <div class="setting-info">
              <div class="setting-hint">{{ t('settings.hints.dashscopeTtsInfo') }}</div>
            </div>
          </div>
        </div>
      </div>

      <div class="provider-section">
        <div class="provider-header">
          <span class="provider-name">OpenAI TTS</span>
          <span class="provider-tag">{{ t('settings.ttsProviderTags.reuseLlmKey') }}</span>
        </div>
        <div class="settings-card mc-surface-card">
          <div class="setting-item">
            <div class="setting-info">
              <div class="setting-hint">{{ t('settings.hints.openaiTtsInfo') }}</div>
            </div>
          </div>
        </div>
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

const settings = reactive({
  ttsEnabled: false,
  ttsProvider: 'auto',
  ttsFallbackEnabled: true,
  ttsAutoMode: 'off',
  ttsDefaultVoice: '',
  ttsSpeed: 1.0,
})

onMounted(async () => {
  await loadSettings()
})

async function loadSettings() {
  const res: any = await settingsApi.get()
  const data = res.data || {}
  settings.ttsEnabled = data.ttsEnabled ?? false
  settings.ttsProvider = data.ttsProvider ?? 'auto'
  settings.ttsFallbackEnabled = data.ttsFallbackEnabled ?? true
  settings.ttsAutoMode = data.ttsAutoMode ?? 'off'
  settings.ttsDefaultVoice = data.ttsDefaultVoice ?? ''
  settings.ttsSpeed = data.ttsSpeed ?? 1.0
}

async function onSaveSettings() {
  await settingsApi.update({
    ttsEnabled: settings.ttsEnabled,
    ttsProvider: settings.ttsProvider,
    ttsFallbackEnabled: settings.ttsFallbackEnabled,
    ttsAutoMode: settings.ttsAutoMode,
    ttsDefaultVoice: settings.ttsDefaultVoice,
    ttsSpeed: settings.ttsSpeed,
  })
  await loadSettings()
  showSavedTip(t('settings.messages.saveSuccess'))
}

function showSavedTip(message: string) {
  savedTip.value = message
  window.setTimeout(() => { savedTip.value = '' }, 2500)
}
</script>

<style scoped>
.settings-section { width: 100%; }
.settings-section.tts-section { max-width: none; }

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

.speed-control { gap: 10px; }
.speed-slider { width: 140px; accent-color: var(--mc-primary); }
.speed-value { font-size: 13px; font-weight: 600; color: var(--mc-text-primary); min-width: 36px; text-align: right; }

.provider-section { margin-top: 24px; }
.provider-header { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; margin-bottom: 12px; }
.provider-name { font-size: 16px; font-weight: 600; color: var(--mc-text-primary); }
.provider-tag { font-size: 12px; padding: 2px 8px; border-radius: var(--mc-radius-sm); background: var(--mc-bg-muted); color: var(--mc-text-secondary); }
.provider-tag.tag-free { background: var(--mc-success-bg); color: var(--mc-success); }

.save-bar { display: flex; justify-content: flex-end; gap: 8px; margin-top: 20px; }

.save-tip { position: fixed; right: 24px; bottom: 24px; background: var(--mc-text-primary); color: var(--mc-text-inverse); padding: 10px 14px; border-radius: var(--mc-radius-md); box-shadow: var(--mc-shadow-strong); }

@media (max-width: 900px) {
  .setting-item { flex-direction: column; }
  .setting-control { width: 100%; justify-content: flex-start; }
}
</style>
