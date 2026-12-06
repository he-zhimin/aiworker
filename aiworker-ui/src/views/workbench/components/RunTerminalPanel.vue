<template>
  <section class="panel">
    <div class="panel-head">
      <span>{{ t('runWorkbench.terminal.header') }}</span>
      <span class="terminal-hint">{{ t('runWorkbench.terminal.hint') }}</span>
    </div>
    <form class="terminal-form" @submit.prevent="run">
      <input
        v-model="command"
        class="cmd-input"
        :placeholder="t('runWorkbench.terminal.commandPlaceholder')"
        :disabled="running"
        autocomplete="off"
      />
      <label class="timeout">
        <span>{{ t('runWorkbench.terminal.timeout') }}</span>
        <input v-model.number="timeoutSecs" type="number" min="1" max="120" :disabled="running" />
      </label>
      <button class="mc-btn mc-btn--primary panel-btn" type="submit" :disabled="running || !command.trim()">
        {{ running ? t('runWorkbench.terminal.running') : t('runWorkbench.terminal.run') }}
      </button>
      <button type="button" class="mc-btn mc-btn--secondary panel-btn" :disabled="running || !history.length" @click="history = []">
        {{ t('runWorkbench.terminal.clear') }}
      </button>
    </form>
    <div v-if="error" class="panel-error">{{ error }}</div>
    <div v-if="!history.length && !error" class="panel-hint">{{ t('runWorkbench.terminal.empty') }}</div>
    <div class="terminal-history">
      <article v-for="(entry, idx) in history" :key="idx" class="term-entry">
        <div class="term-line">
          <code class="term-cmd">$ {{ entry.command }}</code>
          <span class="term-exit" :class="{ bad: entry.result.exitCode !== 0 }">
            {{ t('runWorkbench.terminal.exitCode', { code: entry.result.exitCode }) }}
          </span>
          <span v-if="entry.result.timedOut" class="term-timeout">{{ t('runWorkbench.terminal.timedOut') }}</span>
        </div>
        <pre v-if="entry.result.stdout" class="term-out">{{ entry.result.stdout }}</pre>
        <pre v-if="entry.result.stderr" class="term-err">{{ entry.result.stderr }}</pre>
      </article>
    </div>
  </section>
</template>

<script setup lang="ts">
import { ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { runWorkbenchApi, type RunTerminalResult } from '@/api'

const props = defineProps<{ runId: string }>()
const { t } = useI18n()

const command = ref('')
const timeoutSecs = ref(30)
const running = ref(false)
const error = ref('')
const history = ref<Array<{ command: string; result: RunTerminalResult }>>([])

function errorText(e: unknown) {
  return (e as Error)?.message || String(e)
}

async function run() {
  const cmd = command.value.trim()
  if (!cmd || running.value) return
  running.value = true
  error.value = ''
  try {
    const res = await runWorkbenchApi.terminal(props.runId, cmd, timeoutSecs.value)
    const result = res.data as unknown as RunTerminalResult
    history.value.unshift({ command: cmd, result })
    command.value = ''
  } catch (e) {
    error.value = t('runWorkbench.terminal.failed', { msg: errorText(e) })
  } finally {
    running.value = false
  }
}
</script>

<style scoped>
.panel {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  border: 1px solid var(--mc-card-border);
  border-radius: var(--mc-radius-md);
  background: var(--mc-card-bg);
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
.terminal-hint {
  font-size: 11px;
  font-weight: 400;
  color: var(--mc-text-tertiary);
}
.terminal-form {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  padding: 10px 14px;
  border-bottom: 1px solid var(--mc-border-light);
}
.panel-btn {
  min-height: 30px;
  padding: 0 12px;
  font-size: 12.5px;
}
.cmd-input {
  flex: 1;
  min-width: 220px;
  padding: 6px 10px;
  border: 1px solid var(--mc-border);
  border-radius: var(--mc-radius-sm);
  background: var(--mc-bg-sunken);
  color: var(--mc-text-primary);
  font-family: var(--mc-font-mono);
  font-size: 12.5px;
}
.cmd-input:focus {
  border-color: var(--mc-primary);
  outline: none;
}
.cmd-input:focus-visible {
  outline: 2px solid var(--mc-primary);
  outline-offset: 2px;
}
.timeout {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
}
.timeout input {
  width: 62px;
  padding: 5px 6px;
  border: 1px solid var(--mc-border);
  border-radius: var(--mc-radius-sm);
  background: var(--mc-card-bg);
  color: var(--mc-text-primary);
}
.timeout input:focus-visible {
  outline: 2px solid var(--mc-primary);
  outline-offset: 2px;
}
.panel-error {
  margin: 12px;
  padding: 10px 12px;
  border-radius: var(--mc-radius-md);
  font-size: 13px;
  color: var(--mc-danger);
  background: var(--mc-danger-bg);
  border: 1px solid var(--mc-danger-border);
}
.panel-hint { padding: 18px 14px; color: var(--mc-text-secondary); font-size: 13px; }
.terminal-history {
  flex: 1;
  overflow: auto;
  padding: 10px 14px;
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.term-entry {
  border: 1px solid var(--mc-border-light);
  border-radius: var(--mc-radius-md);
  padding: 8px 10px;
  background: var(--mc-bg-sunken);
}
.term-line {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
  font-size: 12px;
}
.term-cmd {
  font-family: var(--mc-font-mono);
  font-weight: 600;
}
.term-exit {
  margin-left: auto;
  font-size: 11px;
  color: var(--mc-text-secondary);
}
.term-exit.bad { color: var(--mc-danger); }
.term-timeout {
  font-size: 11px;
  color: var(--mc-warning);
}
.term-out,
.term-err {
  margin: 6px 0 0;
  padding: 8px;
  border-radius: var(--mc-radius-sm);
  background: var(--mc-card-bg);
  font-family: var(--mc-font-mono);
  font-size: 11px;
  line-height: 1.45;
  white-space: pre-wrap;
  word-break: break-word;
  max-height: 260px;
  overflow: auto;
}
.term-err { color: var(--mc-danger); }
</style>
