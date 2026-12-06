<template>
  <div class="catalog-row">
    <img
      class="catalog-row__icon"
      :src="iconUrl"
      :alt="provider.name"
      @error="onIconError"
    />
    <div class="catalog-row__meta">
      <div class="catalog-row__name">{{ provider.name }}</div>
      <div class="catalog-row__id">{{ provider.id }}</div>
    </div>
    <button
      v-if="!provider.enabled"
      class="mc-btn mc-btn--primary catalog-row__cta"
      :disabled="busy"
      @click="$emit('enable', provider)"
    >
      {{ busy ? t('common.loading') : t('settings.model.enable') }}
    </button>
    <span v-else class="catalog-row__badge">{{ t('settings.model.alreadyEnabled') }}</span>
  </div>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import type { ProviderInfo } from '@/types'

const props = defineProps<{
  provider: ProviderInfo
  togglingId: string | null
  getProviderIcon: (id: string) => string
  onIconError: (e: Event) => void
}>()

defineEmits<{
  enable: [provider: ProviderInfo]
}>()

const { t } = useI18n()

const iconUrl = computed(() => props.getProviderIcon(props.provider.id))
const busy = computed(() => props.togglingId === props.provider.id)
</script>

<style scoped>
.catalog-row {
  display: flex;
  align-items: center;
  gap: 14px;
  padding: 12px 16px;
  background: transparent;
  transition: background 0.18s ease;
  cursor: default;
}
.catalog-row + .catalog-row {
  border-top: 1px solid var(--mc-border-light);
}
.catalog-row:hover {
  background: var(--mc-bg-muted);
}

.catalog-row__icon {
  width: 32px;
  height: 32px;
  flex-shrink: 0;
  border-radius: var(--mc-radius-sm);
  object-fit: contain;
}
/*
 * 深色模式下部分单色 logo 会融进面板背景，统一给它们一块浅底方砖，
 * 与卡片上的图标底座使用同一套扁平语言。
 */
:global(html.dark .catalog-row__icon) {
  background: var(--mc-bg-muted);
  border: 1px solid var(--mc-border);
  padding: 3px;
  box-sizing: border-box;
}
.catalog-row__meta {
  flex: 1;
  min-width: 0;
}
.catalog-row__name {
  font-size: 14px;
  font-weight: 600;
  color: var(--mc-text-primary);
  letter-spacing: -0.005em;
}
.catalog-row__id {
  margin-top: 2px;
  font-size: 12px;
  color: var(--mc-text-tertiary);
  font-family: var(--mc-font-mono);
}

.catalog-row__cta {
  flex-shrink: 0;
  min-height: 32px;
  padding: 0 14px;
  font-size: 13px;
}

.catalog-row__badge {
  flex-shrink: 0;
  padding: 6px 12px;
  border-radius: var(--mc-radius-full);
  background: var(--mc-bg-muted);
  color: var(--mc-text-tertiary);
  font-size: 12px;
  font-weight: 500;
}
</style>
