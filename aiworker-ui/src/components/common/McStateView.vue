<template>
  <div
    class="mc-state-view"
    :class="`mc-state-view--${state}`"
    :role="state === 'error' ? 'alert' : 'status'"
  >
    <div class="mc-state-view__icon">
      <slot name="icon">
        <span v-if="state === 'loading'" class="mc-state-view__spinner" aria-hidden="true"></span>
        <span v-else aria-hidden="true">{{ state === 'error' ? '!' : '—' }}</span>
      </slot>
    </div>
    <h3 v-if="title" class="mc-state-view__title">{{ title }}</h3>
    <p v-if="description" class="mc-state-view__desc">{{ description }}</p>
    <div v-if="$slots.action || (state === 'error' && retryText)" class="mc-state-view__action">
      <slot name="action">
        <button type="button" class="mc-btn mc-btn--secondary mc-state-view__retry" @click="emit('retry')">
          {{ retryText }}
        </button>
      </slot>
    </div>
  </div>
</template>

<script setup lang="ts">
withDefaults(defineProps<{
  state: 'loading' | 'empty' | 'error'
  title?: string
  description?: string
  retryText?: string
}>(), {
  title: '',
  description: '',
  retryText: '',
})

const emit = defineEmits<{
  retry: []
}>()
</script>

<style scoped>
.mc-state-view__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 36px;
  height: 36px;
  border-radius: var(--mc-radius-full);
  background: var(--mc-bg-muted);
  color: var(--mc-text-secondary);
  font-size: 18px;
  font-weight: 700;
}

.mc-state-view__spinner {
  width: 18px;
  height: 18px;
  border: 2px solid var(--mc-border);
  border-top-color: var(--mc-primary);
  border-radius: 50%;
  animation: mc-state-spin 0.8s linear infinite;
}

.mc-state-view__action {
  margin-top: 8px;
}

@keyframes mc-state-spin {
  to { transform: rotate(360deg); }
}

@media (prefers-reduced-motion: reduce) {
  .mc-state-view__spinner {
    animation: none;
  }
}
</style>
