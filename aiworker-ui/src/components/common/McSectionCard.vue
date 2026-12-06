<template>
  <section class="mc-section-card">
    <button
      v-if="collapsible"
      type="button"
      class="mc-section-card__header"
      :aria-expanded="open"
      :aria-controls="panelId"
      @click="toggle"
    >
      <span class="mc-section-card__heading">
        <span class="mc-section-card__title">{{ title }}</span>
        <span v-if="subtitle" class="mc-section-card__subtitle">{{ subtitle }}</span>
      </span>
      <svg
        class="mc-section-card__chevron"
        :class="{ 'mc-section-card__chevron--open': open }"
        width="16"
        height="16"
        viewBox="0 0 24 24"
        fill="none"
        stroke="currentColor"
        stroke-width="2"
        aria-hidden="true"
      >
        <polyline points="9 18 15 12 9 6" />
      </svg>
    </button>

    <div v-else class="mc-section-card__header">
      <div class="mc-section-card__heading">
        <h2 class="mc-section-card__title">{{ title }}</h2>
        <p v-if="subtitle" class="mc-section-card__subtitle">{{ subtitle }}</p>
      </div>
    </div>

    <div v-if="$slots.toolbar" class="mc-section-card__toolbar">
      <slot name="toolbar" />
    </div>

    <div :id="panelId" class="mc-section-card__body" :hidden="collapsible && !open">
      <slot />
    </div>

    <div v-if="$slots.footer" class="mc-section-card__footer">
      <slot name="footer" />
    </div>
  </section>
</template>

<script setup lang="ts">
import { ref, useId } from 'vue'

const props = withDefaults(defineProps<{
  title?: string
  subtitle?: string
  collapsible?: boolean
  defaultOpen?: boolean
}>(), {
  title: '',
  subtitle: '',
  collapsible: false,
  defaultOpen: true,
})

const emit = defineEmits<{
  toggle: [open: boolean]
}>()

const panelId = useId()
const open = ref(props.defaultOpen)

function toggle() {
  open.value = !open.value
  emit('toggle', open.value)
}
</script>
