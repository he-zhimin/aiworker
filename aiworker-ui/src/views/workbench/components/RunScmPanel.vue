<template>
  <section class="panel">
    <div class="panel-head">
      <span>{{ t('runWorkbench.scm.header') }}</span>
      <button class="mc-btn mc-btn--secondary panel-tool-btn" :disabled="loading" @click="reload">{{ t('runWorkbench.refresh') }}</button>
    </div>
    <div v-if="error" class="panel-error">{{ error }}</div>
    <div v-else-if="loading && !snapshot" class="panel-hint">{{ t('runWorkbench.scm.loading') }}</div>
    <div v-else-if="snapshot && !snapshot.repository" class="panel-hint">{{ t('runWorkbench.scm.notRepo') }}</div>
    <div v-else-if="!repos.length" class="panel-hint">{{ t('runWorkbench.scm.empty') }}</div>
    <div v-else class="repo-list">
      <article v-for="repo in repos" :key="repo.name" class="repo-card">
        <header class="repo-name">{{ repo.name }}</header>
        <div class="repo-grid">
          <div>
            <div class="repo-label">{{ t('runWorkbench.scm.status') }}</div>
            <pre class="repo-pre">{{ repo.status || '-' }}</pre>
          </div>
          <div>
            <div class="repo-label">{{ t('runWorkbench.scm.diffStat') }}</div>
            <pre class="repo-pre">{{ repo.diffStat || '-' }}</pre>
          </div>
          <div class="repo-span">
            <div class="repo-label">{{ t('runWorkbench.scm.log') }}</div>
            <pre class="repo-pre">{{ repo.log || '-' }}</pre>
          </div>
        </div>
      </article>
    </div>
  </section>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { runWorkbenchApi, type RunScmSnapshot } from '@/api'

const props = defineProps<{ runId: string }>()
const { t } = useI18n()

const snapshot = ref<RunScmSnapshot | null>(null)
const loading = ref(false)
const error = ref('')

const repos = computed(() => snapshot.value?.repos ?? [])

function errorText(e: unknown) {
  return (e as Error)?.message || String(e)
}

async function reload() {
  loading.value = true
  error.value = ''
  try {
    const res = await runWorkbenchApi.scm(props.runId)
    snapshot.value = res.data as unknown as RunScmSnapshot
  } catch (e) {
    snapshot.value = null
    error.value = t('runWorkbench.scm.loadFailed', { msg: errorText(e) })
  } finally {
    loading.value = false
  }
}

onMounted(reload)
watch(() => props.runId, reload)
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
  padding: 10px 14px;
  border-bottom: 1px solid var(--mc-border-light);
  font-size: 13px;
  font-weight: 600;
}
.panel-error {
  margin: 12px;
  padding: 10px 12px;
  border-radius: 8px;
  font-size: 13px;
  background: var(--workflows-errors-panel-bg);
  border: 1px solid var(--workflows-errors-panel-border);
}
.panel-hint { padding: 24px; opacity: 0.7; font-size: 13px; }
.repo-list {
  flex: 1;
  overflow: auto;
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.repo-card {
  border: 1px solid var(--mc-border-light);
  border-radius: 8px;
  padding: 10px 12px;
  background: var(--mc-bg-sunken);
}
.repo-name { font-weight: 600; font-size: 13px; margin-bottom: 8px; }
.repo-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(240px, 1fr));
  gap: 10px;
}
.repo-span { grid-column: 1 / -1; }
.repo-label {
  font-size: 10px;
  text-transform: uppercase;
  letter-spacing: 0.04em;
  opacity: 0.6;
  margin-bottom: 4px;
}
.repo-pre {
  margin: 0;
  padding: 8px;
  border-radius: 6px;
  background: var(--mc-bg-elevated);
  font-family: 'JetBrains Mono', Consolas, monospace;
  font-size: 11px;
  line-height: 1.45;
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 220px;
  overflow: auto;
}
.panel-tool-btn {
  min-height: 26px;
  padding: 0 10px;
  border-radius: 6px;
  font-size: 12.5px;
  font-weight: 500;
}
button:disabled { opacity: 0.5; cursor: not-allowed; }
</style>
