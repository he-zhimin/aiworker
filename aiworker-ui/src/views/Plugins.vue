<template>
  <div class="mc-page-shell">
    <div class="mc-page-frame">
      <div class="mc-page-inner plugins-page">
        <div class="mc-page-header">
          <div class="mc-page-header__main">
            <div class="mc-page-kicker">Extension</div>
            <h1 class="mc-page-title">{{ t('plugins.title') }}</h1>
            <p class="mc-page-desc">{{ t('plugins.desc') }}</p>
          </div>
          <div class="mc-page-header__actions">
            <button class="mc-btn mc-btn--secondary" @click="refresh">
              <svg width="16" height="16" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
                <polyline points="23 4 23 10 17 10"/>
                <path d="M20.49 15a9 9 0 1 1-2.12-9.36L23 10"/>
              </svg>
              {{ t('plugins.refresh') }}
            </button>
          </div>
        </div>

        <!-- Loading -->
        <div v-if="loading" class="loading-state mc-surface-card">
          <div class="loading-spinner"></div>
          <p>{{ t('plugins.loading') }}</p>
        </div>

        <!-- Plugin Cards -->
        <div v-else class="plugins-grid">
          <div v-for="plugin in plugins" :key="plugin.name" class="plugin-card mc-surface-card">
            <div class="plugin-header">
              <div class="plugin-icon-wrap">
                <svg width="20" height="20" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                  <rect x="2" y="7" width="20" height="14" rx="2" ry="2"/>
                  <path d="M16 3h-8v4h8V3z"/>
                </svg>
              </div>
              <div class="plugin-meta">
                <div class="plugin-name">{{ plugin.displayName || plugin.name }}</div>
                <div class="plugin-version">v{{ plugin.version }}</div>
              </div>
              <label class="toggle-switch" :class="{ disabled: toggling === plugin.name }">
                <input type="checkbox" :checked="plugin.enabled"
                       :disabled="toggling === plugin.name"
                       @change="togglePlugin(plugin)" />
                <span class="toggle-slider"></span>
              </label>
            </div>

            <p class="plugin-desc">{{ plugin.description || t('plugins.noDescription') }}</p>

            <div class="plugin-details">
              <div class="plugin-detail-row">
                <span class="detail-label">{{ t('plugins.type') }}</span>
                <span class="type-badge" :class="'type-' + plugin.type">{{ plugin.type }}</span>
              </div>
              <div class="plugin-detail-row" v-if="plugin.author">
                <span class="detail-label">{{ t('plugins.author') }}</span>
                <span class="detail-value">{{ plugin.author }}</span>
              </div>
              <div class="plugin-detail-row">
                <span class="detail-label">{{ t('plugins.status') }}</span>
                <span class="status-badge" :class="'status-' + (plugin.status || '').toLowerCase()">
                  {{ plugin.status }}
                </span>
              </div>
            </div>

            <!-- Registered capabilities -->
            <div class="plugin-capabilities" v-if="hasCapabilities(plugin)">
              <div class="capability-section" v-if="plugin.registeredTools?.length">
                <span class="capability-label">{{ t('plugins.tools') }}:</span>
                <span class="capability-tag" v-for="tool in plugin.registeredTools" :key="tool">{{ tool }}</span>
              </div>
              <div class="capability-section" v-if="plugin.registeredChannels?.length">
                <span class="capability-label">{{ t('plugins.channels') }}:</span>
                <span class="capability-tag" v-for="ch in plugin.registeredChannels" :key="ch">{{ ch }}</span>
              </div>
              <div class="capability-section" v-if="plugin.registeredProvider">
                <span class="capability-label">{{ t('plugins.provider') }}:</span>
                <span class="capability-tag">{{ plugin.registeredProvider }}</span>
              </div>
              <div class="capability-section" v-if="plugin.registeredMemoryProvider">
                <span class="capability-label">{{ t('plugins.memoryProvider') }}:</span>
                <span class="capability-tag">{{ plugin.registeredMemoryProvider }}</span>
              </div>
              <div class="capability-section" v-if="plugin.registeredSearchProviders?.length">
                <span class="capability-label">{{ t('plugins.searchProviders') }}:</span>
                <span class="capability-tag" v-for="sp in plugin.registeredSearchProviders" :key="sp">{{ sp }}</span>
              </div>
            </div>

            <!-- Plugin actions -->
            <div class="plugin-actions" v-if="plugin.configSchema && Object.keys(plugin.configSchema).length > 0">
              <button type="button" class="mc-btn mc-btn--secondary btn-configure" @click="openConfigDialog(plugin)">
                {{ t('plugins.configure') }}
              </button>
            </div>

            <!-- Error message -->
            <div class="plugin-error" v-if="plugin.errorMessage">
              <svg width="14" height="14" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2">
                <circle cx="12" cy="12" r="10"/>
                <line x1="15" y1="9" x2="9" y2="15"/>
                <line x1="9" y1="9" x2="15" y2="15"/>
              </svg>
              {{ plugin.errorMessage }}
            </div>
          </div>
        </div>

        <!-- Empty state -->
        <div v-if="plugins.length === 0 && !loading" class="empty-state mc-surface-card">
          <svg width="48" height="48" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.5" class="empty-icon">
            <rect x="2" y="7" width="20" height="14" rx="2" ry="2"/>
            <path d="M16 3h-8v4h8V3z"/>
          </svg>
          <p class="empty-title">{{ t('plugins.emptyTitle') }}</p>
          <p class="empty-hint">{{ t('plugins.emptyHint') }}</p>
        </div>

        <!-- Config modal -->
        <div v-if="configDialogPlugin" class="modal-overlay" @click.self="closeConfigDialog">
          <div class="modal" role="dialog" aria-modal="true" :aria-label="t('plugins.configTitle')">
            <div class="modal-header">
              <h2>{{ t('plugins.configTitle') }} — {{ configDialogPlugin.displayName || configDialogPlugin.name }}</h2>
              <button
                type="button"
                class="modal-close"
                @click="closeConfigDialog"
                :aria-label="t('common.close')"
                :title="t('common.close')"
              >&times;</button>
            </div>
            <div class="modal-body">
              <div v-for="(field, key) in configDialogPlugin.configSchema" :key="key" class="config-field">
                <label :for="`plugin-config-${key}`">
                  {{ key }}
                  <span v-if="field.required" class="required-mark">*{{ t('plugins.configRequired') }}</span>
                </label>
                <p v-if="field.description" class="config-field-desc">{{ field.description }}</p>
                <input
                  v-if="field.secret"
                  :id="`plugin-config-${key}`"
                  type="password"
                  v-model="configDraft[key]"
                  class="form-input"
                  :placeholder="t('plugins.configSecretPlaceholder')"
                  autocomplete="off"
                />
                <input
                  v-else
                  :id="`plugin-config-${key}`"
                  type="text"
                  v-model="configDraft[key]"
                  class="form-input"
                />
              </div>
            </div>
            <div class="modal-footer">
              <button type="button" class="mc-btn mc-btn--secondary" @click="closeConfigDialog">{{ t('plugins.configCancel') }}</button>
              <button type="button" class="mc-btn mc-btn--primary" @click="saveConfigDialog">{{ t('plugins.configSave') }}</button>
            </div>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { ref, onMounted, onUnmounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { mcToast } from '@/composables/useMcToast'
import { pluginApi } from '@/api'

const { t } = useI18n()

interface PluginConfigField {
  type: string
  required?: boolean
  secret?: boolean
  description?: string
}

interface PluginInfo {
  name: string
  version: string
  type: string
  displayName: string
  description: string
  author: string
  enabled: boolean
  status: string
  errorMessage?: string
  jarPath?: string
  registeredTools?: string[]
  registeredChannels?: string[]
  registeredProvider?: string
  registeredMemoryProvider?: string
  registeredSearchProviders?: string[]
  configSchema?: Record<string, PluginConfigField>
  currentConfig?: Record<string, any>
}

const plugins = ref<PluginInfo[]>([])
const loading = ref(false)
const toggling = ref<string | null>(null)

async function loadPlugins() {
  loading.value = true
  try {
    const res = await pluginApi.list()
    plugins.value = res.data || []
  } catch (e: any) {
    mcToast.error(t('plugins.loadFailed'))
  } finally {
    loading.value = false
  }
}

async function togglePlugin(plugin: PluginInfo) {
  toggling.value = plugin.name
  try {
    if (plugin.enabled) {
      await pluginApi.disable(plugin.name)
      mcToast.success(t('plugins.disabled', { name: plugin.displayName || plugin.name }))
    } else {
      await pluginApi.enable(plugin.name)
      mcToast.success(t('plugins.enabled', { name: plugin.displayName || plugin.name }))
    }
    await loadPlugins()
  } catch (e: any) {
    mcToast.error(e.message || t('plugins.toggleFailed'))
    await loadPlugins()
  } finally {
    toggling.value = null
  }
}

function refresh() {
  loadPlugins()
}

function hasCapabilities(plugin: PluginInfo): boolean {
  return !!(
    plugin.registeredTools?.length ||
    plugin.registeredChannels?.length ||
    plugin.registeredProvider ||
    plugin.registeredMemoryProvider ||
    plugin.registeredSearchProviders?.length
  )
}

const configDialogPlugin = ref<PluginInfo | null>(null)
const configDraft = ref<Record<string, string>>({})

function openConfigDialog(plugin: PluginInfo) {
  configDialogPlugin.value = plugin
  const draft: Record<string, string> = {}
  for (const key of Object.keys(plugin.configSchema || {})) {
    // secret fields always start blank (never echo plaintext); non-secret fields echo the current value
    draft[key] = plugin.configSchema![key].secret ? '' : (plugin.currentConfig?.[key] ?? '')
  }
  configDraft.value = draft
}

function closeConfigDialog() {
  configDialogPlugin.value = null
  configDraft.value = {}
}

async function saveConfigDialog() {
  if (!configDialogPlugin.value) return
  // Only submit non-blank fields: blank secret means "keep unchanged"; non-secret fields may submit an empty string to overwrite.
  const payload: Record<string, string> = {}
  for (const [key, value] of Object.entries(configDraft.value)) {
    const schema = configDialogPlugin.value.configSchema![key]
    if (schema.secret && !value) continue
    payload[key] = value
  }
  try {
    await pluginApi.updateConfig(configDialogPlugin.value.name, payload)
    mcToast.success(t('plugins.configSaved'))
    closeConfigDialog()
    await refresh()
  } catch (e: any) {
    mcToast.error(e?.message || t('plugins.configFailed'))
  }
}

function handleEscapeKey(e: KeyboardEvent) {
  if (e.key === 'Escape' && configDialogPlugin.value) closeConfigDialog()
}

onMounted(() => {
  loadPlugins()
  window.addEventListener('keydown', handleEscapeKey)
})

onUnmounted(() => {
  window.removeEventListener('keydown', handleEscapeKey)
})
</script>

<style scoped>
.plugins-page {
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.plugins-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(320px, 1fr));
  gap: 16px;
}

.plugin-card {
  padding: 18px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}

/* Static card — hover only sharpens the border, never lifts */
.plugin-card:hover {
  border-color: var(--mc-border-strong);
  box-shadow: var(--mc-shadow-soft);
}

.plugin-header {
  display: flex;
  align-items: center;
  gap: 12px;
}

.plugin-icon-wrap {
  width: 40px;
  height: 40px;
  border: 1px solid var(--mc-border-light);
  border-radius: var(--mc-radius-md);
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--mc-bg-muted);
  color: var(--mc-text-secondary);
  flex-shrink: 0;
}

.plugin-meta {
  flex: 1;
  min-width: 0;
}

.plugin-name {
  font-weight: 600;
  font-size: var(--mc-text-base);
  color: var(--mc-text-primary);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.plugin-version {
  font-size: var(--mc-text-xs);
  color: var(--mc-text-tertiary);
  margin-top: 2px;
}

.plugin-desc {
  font-size: var(--mc-text-sm);
  color: var(--mc-text-secondary);
  line-height: var(--mc-leading-normal);
  margin: 0;
}

.plugin-details {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.plugin-detail-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: var(--mc-text-sm);
}

.detail-label {
  color: var(--mc-text-tertiary);
  min-width: 60px;
}

.detail-value {
  color: var(--mc-text-secondary);
}

.type-badge {
  font-size: var(--mc-text-xs);
  padding: 2px 8px;
  border-radius: var(--mc-radius-full);
  font-weight: 600;
  letter-spacing: 0.02em;
  text-transform: uppercase;
}
.type-tool { background: var(--mc-primary-bg); color: var(--mc-primary); }
.type-provider { background: var(--mc-warning-bg); color: var(--mc-warning); }
.type-channel { background: var(--mc-success-bg); color: var(--mc-success); }
.type-memory { background: var(--mc-bg-muted); color: var(--mc-text-secondary); }

.status-badge {
  font-size: var(--mc-text-xs);
  padding: 2px 8px;
  border-radius: var(--mc-radius-full);
  font-weight: 600;
}
.status-enabled { background: var(--mc-success-bg); color: var(--mc-success); }
.status-disabled { background: var(--mc-bg-muted); color: var(--mc-text-tertiary); }
.status-error { background: var(--mc-danger-bg); color: var(--mc-danger); }
.status-loaded { background: var(--mc-primary-bg); color: var(--mc-primary); }

.plugin-capabilities {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding-top: 8px;
  border-top: 1px solid var(--mc-border-light);
}

.capability-section {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
  font-size: var(--mc-text-xs);
}

.capability-label {
  color: var(--mc-text-tertiary);
  font-weight: 500;
}

.capability-tag {
  background: var(--mc-bg-muted);
  color: var(--mc-text-secondary);
  padding: 1px 6px;
  border-radius: var(--mc-radius-sm);
  font-family: var(--mc-font-mono);
  font-size: var(--mc-text-xs);
}

.plugin-error {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  padding: 8px 10px;
  background: var(--mc-danger-bg);
  border-radius: var(--mc-radius-sm);
  font-size: var(--mc-text-sm);
  color: var(--mc-danger);
  line-height: var(--mc-leading-normal);
}
.plugin-error svg { flex-shrink: 0; margin-top: 1px; }

.plugin-actions {
  display: flex;
  justify-content: flex-end;
}

.btn-configure { min-height: 30px; padding: 0 12px; font-size: var(--mc-text-sm); }

/* Config modal */
.modal-overlay { position: fixed; inset: 0; background: var(--plugins-modal-overlay-bg); display: flex; align-items: center; justify-content: center; z-index: 1000; padding: 20px; }
.modal {
  background: var(--mc-card-bg);
  border: 1px solid var(--mc-border);
  border-radius: var(--mc-radius-xl);
  box-shadow: var(--mc-shadow-strong);
  width: 480px;
  max-width: 100%;
  max-height: 80vh;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
.modal-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 16px 20px;
  border-bottom: 1px solid var(--mc-border);
}
.modal-header h2 { font-size: var(--mc-text-base); margin: 0; color: var(--mc-text-primary); }
.modal-close {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: var(--mc-icon-button-size);
  height: var(--mc-icon-button-size);
  border: 0;
  border-radius: var(--mc-radius-sm);
  background: transparent;
  cursor: pointer;
  font-size: var(--mc-text-lg);
  line-height: 1;
  color: var(--mc-text-tertiary);
  flex-shrink: 0;
}
.modal-close:hover { background: var(--mc-bg-muted); color: var(--mc-text-primary); }
.modal-close:focus-visible { outline: 2px solid var(--mc-primary); outline-offset: 2px; }
.modal-body { padding: 16px 20px; overflow-y: auto; }
.modal-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  padding: 14px 20px;
  border-top: 1px solid var(--mc-border);
}

.config-field { margin: 14px 0; }
.config-field:first-child { margin-top: 0; }
.config-field label { display: block; font-weight: 600; margin-bottom: 4px; color: var(--mc-text-primary); font-size: var(--mc-text-sm); }
.config-field-desc { font-size: var(--mc-text-xs); color: var(--mc-text-tertiary); margin: 2px 0 6px; }
.config-field .form-input {
  width: 100%;
  min-height: var(--mc-control-height);
  border: 1px solid var(--mc-border);
  border-radius: var(--mc-radius-sm);
  padding: 0 12px;
  font-family: inherit;
  font-size: var(--mc-text-sm);
  box-sizing: border-box;
  background: var(--mc-card-bg);
  color: var(--mc-text-primary);
  transition: border-color 0.15s ease, box-shadow 0.15s ease;
}
.config-field .form-input:focus-visible,
.config-field .form-input:focus {
  outline: 2px solid var(--mc-primary);
  outline-offset: 2px;
  border-color: var(--mc-primary);
}
.required-mark { font-size: var(--mc-text-xs); color: var(--mc-danger); font-weight: 400; margin-left: 6px; }

/* Toggle switch (reuse pattern from Tools.vue) */
.toggle-switch { position: relative; display: inline-block; width: 36px; height: 20px; flex-shrink: 0; }
.toggle-switch input { opacity: 0; width: 0; height: 0; }
.toggle-slider {
  position: absolute; cursor: pointer; top: 0; left: 0; right: 0; bottom: 0;
  background: var(--mc-border-strong); border-radius: var(--mc-radius-full); transition: background 0.2s;
}
.toggle-slider:before {
  position: absolute; content: ""; height: 16px; width: 16px; left: 2px; bottom: 2px;
  background: var(--mc-card-bg); border-radius: var(--mc-radius-full); transition: transform 0.2s;
}
.toggle-switch input:checked + .toggle-slider { background: var(--mc-primary); }
.toggle-switch input:checked + .toggle-slider:before { transform: translateX(16px); }
.toggle-switch input:focus-visible + .toggle-slider { outline: 2px solid var(--mc-primary); outline-offset: 2px; }
.toggle-switch.disabled { opacity: 0.5; pointer-events: none; }

/* Loading state */
.loading-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 48px 24px;
  text-align: center;
  color: var(--mc-text-tertiary);
}
.loading-state:hover { box-shadow: var(--mc-shadow-soft); }
.loading-spinner {
  width: 28px; height: 28px;
  border: 3px solid var(--mc-border);
  border-top-color: var(--mc-primary);
  border-radius: var(--mc-radius-full);
  animation: spin 0.7s linear infinite;
  margin-bottom: 12px;
}
@keyframes spin { to { transform: rotate(360deg); } }

/* Empty state */
.empty-state {
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: 48px 24px;
  text-align: center;
}
.empty-state:hover { box-shadow: var(--mc-shadow-soft); }
.empty-icon { color: var(--mc-text-tertiary); margin-bottom: 12px; }
.empty-title { font-weight: 600; font-size: var(--mc-text-base); color: var(--mc-text-primary); margin: 0 0 4px; }
.empty-hint { font-size: var(--mc-text-sm); color: var(--mc-text-tertiary); margin: 0; }

@media (max-width: 480px) {
  .plugins-grid { grid-template-columns: 1fr; }
}
</style>
