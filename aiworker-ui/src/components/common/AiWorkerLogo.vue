<template>
  <img
    class="aiworker-logo"
    src="/logo/aiworker_icon.png"
    :width="size"
    :height="size"
    :alt="alt"
    :aria-label="alt"
    draggable="false"
  />
</template>

<script setup lang="ts">
withDefaults(defineProps<{
  size?: number
  alt?: string
}>(), {
  size: 32,
  alt: 'AIWorker',
})
</script>

<style scoped>
.aiworker-logo {
  display: block;
  flex-shrink: 0;
  object-fit: contain;
}
</style>