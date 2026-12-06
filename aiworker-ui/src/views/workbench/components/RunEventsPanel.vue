<template>
  <section class="panel">
    <div class="panel-head">
      <span>{{ t('runWorkbench.events.header', { count: events.length }) }}</span>
      <div class="panel-tools">
        <span v-if="pollError" class="poll-err" :title="pollError">{{ t('runWorkbench.events.pollError') }}</span>
        <label class="filter">
          <span>{{ t('runWorkbench.events.type') }}</span>
          <select v-model="typeFilter">
            <option value="">{{ t('runWorkbench.events.allTypes') }}</option>
            <option v-for="type in types" :key="type" :value="type">{{ type }}</option>
          </select>
        </label>
        <span class="poll-hint">{{ t('runWorkbench.events.polling') }}</span>
      </div>
    </div>
    <div v-if="error" class="panel-error">{{ error }}</div>
    <div v-else-if="loading && !events.length" class="panel-hint">{{ t('runWorkbench.events.loading') }}</div>
    <div v-else-if="!filtered.length" class="panel-hint">{{ t('runWorkbench.events.empty') }}</div>
    <ul v-else class="event-list">
      <li v-for="event in filtered" :key="event.eventId" class="event-row">
        <div class="event-line">
          <span class="event-seq">#{{ event.eventSeq }}</span>
          <span class="event-type">{{ event.eventType }}</span>
          <span v-if="event.nodeName" class="event-node">{{ event.nodeName }}</span>
          <span class="event-time">{{ formatTime(event.createdAt) }}</span>
        </div>
        <details class="event-payload">
          <summary>{{ preview(event.payload) }}</summary>
          <pre>{{ pretty(event.payload) }}</pre>
        </details>
      </li>
    </ul>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { runWorkbenchApi, type RunWorkbenchEvent } from '@/api'

const props = defineProps<{ runId: string }>()
const { t } = useI18n()

const POLL_MS = 2000
const MAX_ROWS = 1000

const events = ref<RunWorkbenchEvent[]>([])
const loading = ref(false)
const error = ref('')
const pollError = ref('')
const typeFilter = ref('')
const afterSeq = ref(0)

let timer: ReturnType<typeof setInterval> | null = null
let inFlight = false

const types = computed(() => Array.from(new Set(events.value.map((e) => e.eventType))).sort())
const filtered = computed(() =>
  typeFilter.value ? events.value.filter((e) => e.eventType === typeFilter.value) : events.value,
)

function errorText(e: unknown) {
  return (e as Error)?.message || String(e)
}

async function fetchOnce() {
  if (!props.runId || inFlight) return
  inFlight = true
  try {
    const res = await runWorkbenchApi.events(props.runId, afterSeq.value, 200)
    const rows = (res.data as RunWorkbenchEvent[]) ?? []
    if (rows.length) {
      const seen = new Set(events.value.map((e) => e.eventId))
      for (const row of rows) {
        if (!seen.has(row.eventId)) events.value.push(row)
      }
      events.value.sort((a, b) => a.eventSeq - b.eventSeq)
      if (events.value.length > MAX_ROWS) events.value = events.value.slice(-MAX_ROWS)
      afterSeq.value = Math.max(afterSeq.value, ...rows.map((r) => r.eventSeq))
    }
    error.value = ''
    pollError.value = ''
  } catch (e) {
    const msg = errorText(e)
    if (!events.value.length) error.value = msg
    else pollError.value = msg
  } finally {
    inFlight = false
    loading.value = false
  }
}

function reset() {
  events.value = []
  afterSeq.value = 0
  error.value = ''
  pollError.value = ''
  typeFilter.value = ''
  loading.value = true
}

onMounted(async () => {
  loading.value = true
  await fetchOnce()
  timer = setInterval(fetchOnce, POLL_MS)
})

onUnmounted(() => {
  if (timer) {
    clearInterval(timer)
    timer = null
  }
})

watch(() => props.runId, async () => {
  reset()
  await fetchOnce()
})

function formatTime(iso?: string | null) {
  if (!iso) return '-'
  return iso.replace('T', ' ').slice(0, 19)
}

function pretty(payload: Record<string, unknown>) {
  try {
    return JSON.stringify(payload, null, 2)
  } catch {
    return String(payload)
  }
}

function preview(payload: Record<string, unknown>) {
  const text = pretty(payload).replace(/\s+/g, ' ')
  return text.length <= 180 ? text : text.slice(0, 179) + '…'
}
</script>

<style scoped>
.panel {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  border: 1px solid var(--mc-border-light);
  border-radius: 10px;
  background: var(--mc-bg-elevated);
  overflow: hidden;
}
.panel-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 10px 14px;
  border-bottom: 1px solid var(--mc-border-light);
  font-size: 13px;
  font-weight: 600;
}
.panel-tools {
  display: flex;
  align-items: center;
  gap: 10px;
  font-weight: 400;
}
.filter {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
}
.filter select {
  padding: 3px 6px;
  border: 1px solid var(--mc-border);
  border-radius: 6px;
  background: transparent;
  color: inherit;
  font-size: 12px;
}
.poll-hint {
  font-size: 11px;
  opacity: 0.55;
}
.poll-err {
  font-size: 11px;
  color: var(--mc-danger);
  max-width: 240px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.panel-error {
  margin: 12px;
  padding: 10px 12px;
  border-radius: 8px;
  font-size: 13px;
  background: var(--workflows-errors-panel-bg);
  border: 1px solid var(--workflows-errors-panel-border);
}
.panel-hint {
  padding: 24px;
  opacity: 0.7;
  font-size: 13px;
}
.event-list {
  list-style: none;
  margin: 0;
  padding: 0;
  overflow: auto;
  flex: 1;
}
.event-row {
  padding: 8px 14px;
  border-bottom: 1px solid var(--mc-border-light);
}
.event-line {
  display: flex;
  align-items: center;
  gap: 10px;
  font-size: 12px;
}
.event-seq {
  font-family: 'JetBrains Mono', Consolas, monospace;
  font-size: 11px;
  opacity: 0.6;
}
.event-type {
  font-weight: 600;
}
.event-node {
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--mc-bg-muted);
  font-size: 11px;
}
.event-time {
  margin-left: auto;
  font-family: 'JetBrains Mono', Consolas, monospace;
  font-size: 11px;
  opacity: 0.6;
}
.event-payload {
  margin-top: 4px;
  font-size: 11.5px;
}
.event-payload summary {
  cursor: pointer;
  font-family: 'JetBrains Mono', Consolas, monospace;
  font-size: 11px;
  opacity: 0.75;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.event-payload pre {
  margin: 6px 0 0;
  padding: 8px;
  border-radius: 6px;
  background: var(--mc-bg-sunken);
  font-family: 'JetBrains Mono', Consolas, monospace;
  font-size: 11px;
  max-height: 260px;
  overflow: auto;
  white-space: pre-wrap;
  word-break: break-word;
}
</style>
