<template>
  <Teleport to="body">
    <div v-if="visible" class="modal-overlay" @click.self="close">
      <div class="modal" role="dialog" aria-modal="true">
        <div class="modal-header">
          <h3>{{ t('workflows.dialogs.publishTitle') }}</h3>
          <button class="modal-close" @click="close" aria-label="close">×</button>
        </div>
        <div class="modal-body">
          <p class="publish-hint">{{ t('workflows.dialogs.publishHint') }}</p>
          <div class="form-group">
            <label for="wf-publish-note">{{ t('workflows.dialogs.publishNote') }}</label>
            <textarea
              id="wf-publish-note"
              ref="noteInput"
              v-model="form.note"
              class="form-input form-textarea"
              :placeholder="t('workflows.dialogs.publishNotePlaceholder')"
              maxlength="500"
              rows="3"
            />
          </div>
        </div>
        <div class="modal-footer">
          <button class="mc-btn mc-btn--ghost" @click="close">{{ t('common.cancel') }}</button>
          <button class="mc-btn mc-btn--primary" :disabled="loading" @click="handleSubmit">
            {{ loading ? t('common.loading') : t('workflows.actions.publish') }}
          </button>
        </div>
      </div>
    </div>
  </Teleport>
</template>

<script setup lang="ts">
import { nextTick, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'

interface Props {
  modelValue: boolean
  loading?: boolean
}
const props = withDefaults(defineProps<Props>(), { loading: false })
const emit = defineEmits<{
  (e: 'update:modelValue', v: boolean): void
  (e: 'submit', payload: { note: string }): void
}>()

const { t } = useI18n()

const visible = ref(props.modelValue)
const form = reactive({ note: '' })
const noteInput = ref<HTMLTextAreaElement | null>(null)

watch(
  () => props.modelValue,
  async (open) => {
    visible.value = open
    if (open) {
      form.note = ''
      await nextTick()
      noteInput.value?.focus()
      document.addEventListener('keydown', onKey)
    } else {
      document.removeEventListener('keydown', onKey)
    }
  }
)
watch(visible, (v) => emit('update:modelValue', v))

function onKey(e: KeyboardEvent) {
  if (e.key === 'Escape' && visible.value) close()
}
function close() {
  visible.value = false
}
function handleSubmit() {
  emit('submit', { note: form.note.trim() })
}
</script>

<style scoped>
.modal-overlay {
  position: fixed;
  inset: 0;
  background: var(--publish-dialog-modal-overlay-bg);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
  z-index: 2100;
  animation: fadeIn 0.15s ease;
}
.modal {
  width: 480px;
  max-width: 100%;
  background: var(--mc-card-bg);
  border: 1px solid var(--mc-border);
  border-radius: var(--mc-radius-xl);
  box-shadow: var(--mc-shadow-strong);
  overflow: hidden;
  animation: slideUp 0.2s ease;
}
.modal-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 14px 18px;
  border-bottom: 1px solid var(--mc-border-light);
}
.modal-header h3 {
  font-size: 16px;
  font-weight: 600;
  color: var(--mc-text-primary);
  margin: 0;
}
.modal-close {
  width: var(--mc-icon-button-size);
  height: var(--mc-icon-button-size);
  border: none;
  background: none;
  color: var(--mc-text-tertiary);
  font-size: 22px;
  line-height: 1;
  cursor: pointer;
  border-radius: var(--mc-radius-sm);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 0;
}
.modal-close:hover {
  background: var(--mc-bg-muted);
  color: var(--mc-text-primary);
}
.modal-close:focus-visible { outline: 2px solid var(--mc-primary); outline-offset: 2px; }
.modal-body {
  padding: 18px;
  display: flex;
  flex-direction: column;
  gap: 14px;
}
.publish-hint {
  font-size: 12.5px;
  color: var(--mc-text-secondary);
  margin: 0;
  line-height: 1.5;
}
.form-group {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.form-group label {
  font-size: 12.5px;
  font-weight: 500;
  color: var(--mc-text-secondary);
}
.form-input {
  width: 100%;
  min-height: var(--mc-control-height);
  padding: 0 12px;
  border: 1px solid var(--mc-border);
  border-radius: var(--mc-radius-sm);
  background: var(--mc-card-bg);
  color: var(--mc-text-primary);
  font-size: 13.5px;
  transition: border-color 0.15s;
  box-sizing: border-box;
  font-family: inherit;
}
.form-input:focus {
  outline: none;
  border-color: var(--mc-primary);
}
.form-input:focus-visible {
  outline: 2px solid var(--mc-primary);
  outline-offset: 1px;
}
.form-textarea {
  resize: vertical;
  padding: 8px 12px;
  font-family: inherit;
}
.modal-footer {
  display: flex;
  justify-content: flex-end;
  gap: 8px;
  padding: 12px 18px 16px;
  border-top: 1px solid var(--mc-border-light);
}

@keyframes fadeIn {
  from { opacity: 0; }
  to { opacity: 1; }
}
@keyframes slideUp {
  from { transform: translateY(8px); opacity: 0; }
  to { transform: translateY(0); opacity: 1; }
}
</style>
