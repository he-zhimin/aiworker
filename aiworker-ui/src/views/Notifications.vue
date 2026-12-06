<template>
  <div class="mc-page-shell">
    <div class="mc-page-frame">
      <div class="mc-page-inner notif-page">
        <div class="mc-page-header">
          <div class="mc-page-header__main">
            <div class="mc-page-kicker">{{ t('notificationCenter.kicker') }}</div>
            <h1 class="mc-page-title">{{ t('notificationCenter.title') }}</h1>
            <p class="mc-page-desc">{{ t('notificationCenter.desc') }}</p>
          </div>
          <div class="mc-page-header__actions header-actions">
            <button class="mc-btn mc-btn--ghost" :disabled="loading" @click="refresh">{{ t('notificationCenter.refresh') }}</button>
            <button class="mc-btn mc-btn--primary" :disabled="busy || unread === 0" @click="markAllRead">
              {{ t('notificationCenter.markAllRead') }}
            </button>
          </div>
        </div>

        <div class="notif-toolbar mc-table-toolbar">
          <span class="unread-count">{{ t('notificationCenter.unreadCount', { n: unread }) }}</span>
          <label class="filter">
            <span>{{ t('notificationCenter.statusFilter') }}</span>
            <select v-model="statusFilter" @change="reloadList">
              <option value="">{{ t('notificationCenter.statuses.all') }}</option>
              <option value="unread">{{ t('notificationCenter.statuses.unread') }}</option>
              <option value="read">{{ t('notificationCenter.statuses.read') }}</option>
              <option value="dismissed">{{ t('notificationCenter.statuses.dismissed') }}</option>
            </select>
          </label>
        </div>

        <div v-if="error" class="panel-error">{{ error }}</div>

        <div class="notif-grid">
          <section class="notif-list-wrap mc-surface-card">
            <div v-if="!items.length && !loading" class="panel-hint">{{ t('notificationCenter.empty') }}</div>
            <ul v-else class="notif-list">
              <li v-for="item in items" :key="item.id" class="notif-row" :class="[`sev-${item.severity}`, { unread: item.status === 'unread' }]">
                <div class="notif-main">
                  <span class="sev-dot" :class="`sev-${item.severity}`"></span>
                  <div class="notif-text">
                    <div class="notif-title">{{ item.title }}</div>
                    <div v-if="item.body" class="notif-body">{{ item.body }}</div>
                    <div class="notif-meta">
                      <span class="notif-cat">{{ item.category }}</span>
                      <span v-if="item.resourceType" class="notif-resource">{{ item.resourceType }}:{{ item.resourceId }}</span>
                      <span class="notif-time">{{ formatTime(item.createTime) }}</span>
                      <span class="notif-status">{{ item.status }}</span>
                    </div>
                  </div>
                </div>
                <div class="notif-actions">
                  <button v-if="item.status === 'unread'" class="mc-btn mc-btn--ghost btn-link" :disabled="busy" @click="markRead(item)">
                    {{ t('notificationCenter.markRead') }}
                  </button>
                  <button v-if="item.status !== 'dismissed'" class="mc-btn mc-btn--ghost btn-link danger" :disabled="busy" @click="dismiss(item)">
                    {{ t('notificationCenter.dismiss') }}
                  </button>
                </div>
              </li>
            </ul>
            <div v-if="hasMore" class="load-more">
              <button class="mc-btn mc-btn--ghost" :disabled="loading" @click="loadMore">{{ t('notificationCenter.loadMore') }}</button>
            </div>
          </section>

          <aside class="pref-panel mc-surface-card">
            <header class="pref-head">
              <h2>{{ t('notificationCenter.preferences.title') }}</h2>
              <p class="pref-desc">{{ t('notificationCenter.preferences.desc') }}</p>
            </header>
            <div class="pref-add">
              <input v-model="newCategory" :placeholder="t('notificationCenter.preferences.addPlaceholder')" @keyup.enter="addCategory" />
              <button class="mc-btn mc-btn--ghost" :disabled="busy || !newCategory.trim()" @click="addCategory">
                {{ t('notificationCenter.preferences.add') }}
              </button>
            </div>
            <div v-if="!prefRows.length" class="panel-hint">{{ t('notificationCenter.preferences.empty') }}</div>
            <ul v-else class="pref-list">
              <li v-for="row in prefRows" :key="row.category" class="pref-row">
                <span class="pref-cat" :title="row.category">{{ row.category }}</span>
                <label class="pref-mute">
                  <input type="checkbox" :checked="row.muted" :disabled="busy" @change="onMuteChange(row, $event)" />
                  <span>{{ t('notificationCenter.preferences.muted') }}</span>
                </label>
                <select
                  class="pref-mode"
                  :value="row.digestMode"
                  :disabled="busy"
                  @change="onModeChange(row, $event)"
                >
                  <option value="immediate">{{ t('notificationCenter.preferences.modes.immediate') }}</option>
                  <option value="daily">{{ t('notificationCenter.preferences.modes.daily') }}</option>
                  <option value="off">{{ t('notificationCenter.preferences.modes.off') }}</option>
                </select>
              </li>
            </ul>
          </aside>
        </div>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { mcToast } from '@/composables/useMcToast'
import {
  notificationApi,
  type NotificationItem,
  type NotificationPreference,
} from '@/api'

const { t } = useI18n()

const PAGE_SIZE = 50

const items = ref<NotificationItem[]>([])
const savedPrefs = ref<NotificationPreference[]>([])
const loading = ref(false)
const busy = ref(false)
const error = ref('')
const statusFilter = ref('')
const offset = ref(0)
const hasMore = ref(false)
const unread = ref(0)
const newCategory = ref('')

interface PrefRow {
  category: string
  muted: boolean
  digestMode: string
}

const categories = computed(() => {
  const set = new Set<string>()
  for (const pref of savedPrefs.value) set.add(pref.category)
  for (const item of items.value) set.add(item.category)
  return Array.from(set).sort()
})

const prefRows = computed<PrefRow[]>(() => categories.value.map((category) => {
  const saved = savedPrefs.value.find((p) => p.category === category)
  return {
    category,
    muted: saved ? Number(saved.muted) !== 0 : false,
    digestMode: saved?.digestMode || 'immediate',
  }
}))

function errorText(e: unknown) {
  return (e as Error)?.message || String(e)
}

function formatTime(iso?: string | null) {
  if (!iso) return '-'
  return iso.replace('T', ' ').slice(0, 19)
}

async function reloadList() {
  loading.value = true
  error.value = ''
  offset.value = 0
  try {
    const res = await notificationApi.list(statusFilter.value || undefined, PAGE_SIZE, 0)
    const rows = (res.data as NotificationItem[]) ?? []
    items.value = rows
    hasMore.value = rows.length === PAGE_SIZE
  } catch (e) {
    items.value = []
    error.value = t('notificationCenter.loadFailed', { msg: errorText(e) })
  } finally {
    loading.value = false
  }
  await loadUnread()
}

async function loadMore() {
  loading.value = true
  try {
    const res = await notificationApi.list(statusFilter.value || undefined, PAGE_SIZE, offset.value + PAGE_SIZE)
    const rows = (res.data as NotificationItem[]) ?? []
    items.value = [...items.value, ...rows]
    offset.value += PAGE_SIZE
    hasMore.value = rows.length === PAGE_SIZE
  } catch (e) {
    mcToast.error(t('notificationCenter.loadFailed', { msg: errorText(e) }))
  } finally {
    loading.value = false
  }
}

async function loadUnread() {
  try {
    const res = await notificationApi.unreadCount()
    unread.value = Number(res.data?.count ?? 0)
  } catch {
    // leave the previous count; the list load already surfaced any hard error
  }
}

async function loadPrefs() {
  try {
    const res = await notificationApi.preferences()
    savedPrefs.value = (res.data as NotificationPreference[]) ?? []
  } catch (e) {
    mcToast.error(t('notificationCenter.preferences.loadFailed', { msg: errorText(e) }))
  }
}

async function refresh() {
  await Promise.all([reloadList(), loadPrefs()])
}

async function markRead(item: NotificationItem) {
  busy.value = true
  try {
    await notificationApi.markRead(item.id)
    item.status = 'read'
    await loadUnread()
  } catch (e) {
    mcToast.error(t('notificationCenter.markReadFailed', { msg: errorText(e) }))
  } finally {
    busy.value = false
  }
}

async function dismiss(item: NotificationItem) {
  busy.value = true
  try {
    await notificationApi.dismiss(item.id)
    items.value = items.value.filter((x) => x.id !== item.id)
    await loadUnread()
  } catch (e) {
    mcToast.error(t('notificationCenter.dismissFailed', { msg: errorText(e) }))
  } finally {
    busy.value = false
  }
}

async function markAllRead() {
  busy.value = true
  try {
    const res = await notificationApi.markAllRead()
    const updated = Number((res.data as { updated?: number })?.updated ?? 0)
    mcToast.success(t('notificationCenter.markAllOk', { n: updated }))
    if (statusFilter.value === 'unread') {
      await reloadList()
    } else {
      for (const item of items.value) {
        if (item.status === 'unread') item.status = 'read'
      }
      await loadUnread()
    }
  } catch (e) {
    mcToast.error(t('notificationCenter.markAllFailed', { msg: errorText(e) }))
  } finally {
    busy.value = false
  }
}

function onMuteChange(row: PrefRow, event: Event) {
  const muted = (event.target as HTMLInputElement | null)?.checked ?? false
  void savePref(row.category, muted, row.digestMode)
}

function onModeChange(row: PrefRow, event: Event) {
  const digestMode = (event.target as HTMLSelectElement | null)?.value ?? 'immediate'
  void savePref(row.category, row.muted, digestMode)
}

async function savePref(category: string, muted: boolean, digestMode: string) {
  busy.value = true
  try {
    const res = await notificationApi.savePreference(category, muted, digestMode)
    const saved = res.data as unknown as NotificationPreference
    if (saved?.category) {
      savedPrefs.value = savedPrefs.value
        .filter((p) => p.category !== saved.category)
        .concat(saved)
    }
    mcToast.success(t('notificationCenter.preferences.saved', { category }))
  } catch (e) {
    mcToast.error(t('notificationCenter.preferences.saveFailed', { msg: errorText(e) }))
    await loadPrefs()
  } finally {
    busy.value = false
  }
}

async function addCategory() {
  const category = newCategory.value.trim()
  if (!category) return
  await savePref(category, false, 'immediate')
  newCategory.value = ''
}

onMounted(refresh)
</script>

<style scoped>
.notif-page {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
  flex: 1;
}
.notif-page :deep(.mc-page-header) {
  align-items: center;
  margin-bottom: 6px;
  flex-shrink: 0;
}
.header-actions { display: flex; gap: 8px; }
.notif-toolbar {
  display: flex;
  align-items: center;
  gap: 16px;
  font-size: 12.5px;
}
.unread-count { font-weight: 600; }
.filter { display: flex; align-items: center; gap: 6px; }
.filter select {
  padding: 4px 8px;
  border: 1px solid var(--mc-border);
  border-radius: 6px;
  background: transparent;
  color: inherit;
  font-size: 12.5px;
}
.notif-grid {
  flex: 1;
  min-height: 0;
  display: grid;
  grid-template-columns: minmax(0, 1fr) minmax(260px, 340px);
  gap: 14px;
  align-items: start;
}
.notif-list-wrap {
  overflow: hidden;
}
.notif-list { list-style: none; margin: 0; padding: 0; }
.notif-row {
  display: flex;
  justify-content: space-between;
  gap: 12px;
  padding: 10px 14px;
  border-bottom: 1px solid var(--mc-border-light);
}
.notif-row.unread { background: var(--mc-primary-bg); }
.notif-main { display: flex; gap: 10px; min-width: 0; }
.sev-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  margin-top: 6px;
  flex-shrink: 0;
  background: var(--mc-border);
}
.sev-dot.sev-warning { background: var(--workflows-state-paused-text); }
.sev-dot.sev-error,
.sev-dot.sev-critical { background: var(--mc-danger); }
.sev-dot.sev-success { background: var(--workflows-state-succeeded-text); }
.notif-text { min-width: 0; }
.notif-title { font-size: 13px; font-weight: 600; }
.notif-body {
  font-size: 12px;
  opacity: 0.8;
  margin-top: 2px;
  white-space: pre-wrap;
  word-break: break-word;
}
.notif-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 4px 12px;
  margin-top: 4px;
  font-size: 11px;
  opacity: 0.7;
}
.notif-cat {
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--mc-bg-muted);
}
.notif-time { font-family: 'JetBrains Mono', Consolas, monospace; }
.notif-actions {
  display: flex;
  flex-direction: column;
  gap: 6px;
  align-items: flex-end;
  flex-shrink: 0;
}
.load-more { padding: 10px; text-align: center; }
.panel-error {
  padding: 10px 12px;
  border-radius: 8px;
  font-size: 13px;
  background: var(--workflows-errors-panel-bg);
  border: 1px solid var(--workflows-errors-panel-border);
}
.panel-hint { padding: 18px 14px; opacity: 0.7; font-size: 13px; }
.pref-panel {
  padding: 14px;
}
.pref-head h2 { margin: 0; font-size: 14px; }
.pref-desc { margin: 4px 0 10px; font-size: 11.5px; opacity: 0.7; }
.pref-add { display: flex; gap: 6px; margin-bottom: 10px; }
.pref-add input {
  flex: 1;
  min-width: 0;
  padding: 5px 8px;
  border: 1px solid var(--mc-border);
  border-radius: 6px;
  background: transparent;
  color: inherit;
  font-size: 12px;
}
.pref-list { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 6px; }
.pref-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12px;
  padding: 6px 8px;
  border-radius: 6px;
  background: var(--mc-bg-sunken);
}
.pref-cat {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-weight: 500;
}
.pref-mute { display: flex; align-items: center; gap: 4px; font-size: 11.5px; }
.pref-mode {
  padding: 3px 6px;
  border: 1px solid var(--mc-border);
  border-radius: 6px;
  background: var(--mc-bg-elevated);
  color: inherit;
  font-size: 11.5px;
}
.btn-link {
  color: var(--mc-primary);
  font-size: 12px;
}
.btn-link.danger { color: var(--mc-danger); }
@media (max-width: 980px) {
  .notif-grid { grid-template-columns: 1fr; }
}
</style>
