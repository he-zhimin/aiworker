<template>
  <section class="mc-form-section">
    <header v-if="title || description || $slots.actions" class="mc-form-section__header">
      <div>
        <h2 v-if="title" class="mc-form-section__title">{{ title }}</h2>
        <p v-if="description" class="mc-form-section__desc">{{ description }}</p>
      </div>
      <div v-if="$slots.actions" class="mc-form-section__actions">
        <slot name="actions" />
      </div>
    </header>
    <slot />
  </section>
</template>

<script setup lang="ts">
defineProps<{
  title?: string
  description?: string
}>()
</script>

<style scoped>
.mc-form-section__actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}
</style>
