<template>
  <header class="mc-page-header mc-page-header--shared">
    <div class="mc-page-header__main">
      <div v-if="kicker" class="mc-page-kicker">{{ kicker }}</div>
      <h1 class="mc-page-title">{{ title }}</h1>
      <p v-if="description" class="mc-page-desc">{{ description }}</p>
      <div v-if="$slots.meta" class="mc-page-header__meta">
        <slot name="meta" />
      </div>
    </div>
    <div v-if="$slots.actions" class="mc-page-header__actions">
      <slot name="actions" />
    </div>
  </header>
</template>

<script setup lang="ts">
defineProps<{
  kicker?: string
  title: string
  description?: string
}>()
</script>

<style scoped>
.mc-page-header--shared {
  align-items: flex-start;
}

.mc-page-header__main,
.mc-page-header__actions {
  min-width: 0;
}

.mc-page-header__actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
  flex-wrap: wrap;
}

.mc-page-header__meta {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  margin-top: 10px;
}

@media (max-width: 900px) {
  .mc-page-header__actions {
    justify-content: flex-start;
  }
}
</style>
