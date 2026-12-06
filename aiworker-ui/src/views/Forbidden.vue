<template>
  <div class="forbidden-page">
    <div class="forbidden-card">
      <div class="forbidden-icon">🚫</div>
      <h1 class="forbidden-title">{{ t('forbidden.title') }}</h1>
      <p class="forbidden-message">{{ t('forbidden.message') }}</p>
      <p v-if="role" class="forbidden-meta">
        {{ t('forbidden.currentRole', { role }) }}
      </p>
      <div class="forbidden-actions">
        <button class="mc-btn mc-btn--primary" @click="goHome">{{ t('forbidden.goChat') }}</button>
        <button class="mc-btn mc-btn--secondary" @click="goBack">{{ t('forbidden.goBack') }}</button>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useWorkspaceStore } from '@/stores/useWorkspaceStore'

const router = useRouter()
const { t } = useI18n()
const store = useWorkspaceStore()

const role = computed(() => store.currentRole || '')

function goHome() {
  router.replace('/chat')
}
function goBack() {
  if (window.history.length > 1) {
    router.back()
  } else {
    router.replace('/chat')
  }
}
</script>

<style scoped>
.forbidden-page {
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 2rem;
}
.forbidden-card {
  max-width: 480px;
  width: 100%;
  text-align: center;
  padding: 3rem 2rem;
  background: var(--mc-card-bg);
  border: 1px solid var(--mc-card-border);
  border-radius: var(--mc-radius-lg);
  box-shadow: var(--mc-shadow-soft);
}
.forbidden-icon {
  font-size: 3rem;
  margin-bottom: 1rem;
}
.forbidden-title {
  font-size: 1.5rem;
  font-weight: 600;
  margin: 0 0 0.5rem;
  color: var(--mc-text-primary);
}
.forbidden-message {
  color: var(--mc-text-secondary);
  margin: 0 0 0.5rem;
  line-height: 1.6;
}
.forbidden-meta {
  color: var(--mc-text-tertiary);
  font-size: 0.875rem;
  margin: 0 0 1.5rem;
}
.forbidden-actions {
  display: flex;
  gap: 0.75rem;
  justify-content: center;
  flex-wrap: wrap;
  margin-top: 1.5rem;
}
</style>
